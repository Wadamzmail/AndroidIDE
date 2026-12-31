/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 *******************************************************************************
 *    sora-editor - the awesome code editor for Android
 *    https://github.com/Rosemoe/sora-editor
 *    Copyright (C) 2020-2023  Rosemoe
 *
 *     This library is free software; you can redistribute it and/or
 *     modify it under the terms of the GNU Lesser General Public
 *     License as published by the Free Software Foundation; either
 *     version 2.1 of the License, or (at your option) any later version.
 *
 *     This library is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *     Lesser General Public License for more details.
 *
 *     You should have received a copy of the GNU Lesser General Public
 *     License along with this library; if not, write to the Free Software
 *     Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301
 *     USA
 *
 *     Please contact Rosemoe by email 2073412493@qq.com if you need
 *     additional information or have any questions
 ******************************************************************************/

package io.github.rosemoe.sora.editor.ts

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.itsaky.androidide.treesitter.TSQueryCapture
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSTree
import dev.mutwakil.androidide.plugins.extensions.DecorationSpan
import dev.mutwakil.androidide.syntax.decoration.EditorDecorationRegistry
import dev.mutwakil.androidide.treesitter.api.TreeSitterQueryCapture
import dev.mutwakil.androidide.treesitter.api.safeExecQueryCursor
import io.github.rosemoe.sora.editor.ts.spans.TsSpanFactory
import io.github.rosemoe.sora.lang.analysis.StyleUpdateRange
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Spans
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.lang.styling.span.SpanConstColorResolver
import io.github.rosemoe.sora.lang.styling.span.SpanExtAttrs
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Spans generator for tree-sitter. Results are cached.
 *
 * Note that this implementation does not support external modifications.
 *
 * @author Rosemoe
 */
class LineSpansGenerator internal constructor(
	internal var tree: TSTree,
	internal var lineCount: Int,
	private val text: TextLines,
	internal var theme: TsTheme,
	private val languageSpec: TsLanguageSpec,
	var scopedVariables: TsScopedVariables,
	private val spanFactory: TsSpanFactory,
	private val requestRedraw: (StyleUpdateRange) -> Unit,
	private val cache: LineSpansCache = LineSpansCache(),
	private val executor: Executor = newExecutor(),
) : Spans {
	companion object {
		const val TAG = "LineSpansGenerator"

		/** How many lines are analyzed at once. */
		private const val CHUNK_LINES = 32

		/**
		 * Delay in milliseconds to batch UI redraws, preventing frame drops
		 * when rapidly calculating multiple lines.
		 */
		const val REDRAW_DEBOUNCE_DELAY_MS = 32L

		/** One thread, which ends by itself when it has had nothing to do. */
		internal fun newExecutor(): Executor =
			ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "TreeSitterWorker") }
				.apply { allowCoreThreadTimeOut(true) }
	}

	/** A capture with the place of its node, as each question to the node is a native call. */
	private class PlacedCapture(
		val capture: TSQueryCapture,
		val startByte: Int,
		val endByte: Int,
	)

	/** The chunks, of [CHUNK_LINES] lines each, that are waiting or being analyzed. */
	private val calculatingChunks = ConcurrentHashMap.newKeySet<Int>()

	private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())

	/**
	 * Tracks content changes so the worker can instantly abort
	 * outdated calculations when the user types.
	 */
	private val contentVersion = AtomicInteger(0)
	private val mainHandler = Handler(Looper.getMainLooper())
	private var isRefreshScheduled = AtomicBoolean(false)

	/** A query can be running when the editor closes the spec. */
	private val hasSpec = languageSpec.acquire()
	private val isDestroyed = AtomicBoolean()

	private val isStale: Boolean
		get() = contentVersion.get() > 0

	/** Makes this the generator whose spans are shown. The lines keep those they have until it has made new ones. */
	fun show() = cache.takeOver(this)

	fun markStale() {
		contentVersion.incrementAndGet()
		// Spans that are ready by now must not replace those that move along with the edit
		cache.release(this)
		scope.launch {
			calculatingChunks.clear()
		}
	}

	/**
	 * Queues the native tree destruction in the background
	 * so it doesn't close while a query is running.
	 */
	fun destroy() {
		scope.cancel()
		calculatingChunks.clear()

		mainHandler.removeCallbacksAndMessages(null)

		if (!isDestroyed.compareAndSet(false, true)) return
		executor.execute {
			runCatching { tree.close() }
			if (hasSpec) languageSpec.release()
		}
	}

	fun captureRegion(
		startIndex: Int,
		endIndex: Int,
	): MutableList<Span> = captureRegions(listOf(startIndex to endIndex)).single()

	/**
	 * The spans of each of the [regions], which are in order. Asking the tree once for many lines is several
	 * times faster than asking for each, because every query begins at the root of the tree.
	 */
	private fun captureRegions(regions: List<Pair<Int, Int>>): List<MutableList<Span>> {
		if (!tree.canAccess() || isStale) return regions.map { mutableListOf(emptySpan(0)) }

		val captures = mutableListOf<PlacedCapture>()
		query(regions.first().first, regions.last().second) { capture ->
			if (languageSpec.isStyled(capture.index)) {
				captures.add(PlacedCapture(capture, capture.node.startByte, capture.node.endByte))
				true
			} else {
				false
			}
		}
		captures.sortBy { it.startByte }

		// The captures of each region, in their order
		val ofRegions = List(regions.size) { mutableListOf<PlacedCapture>() }
		var first = 0
		for (capture in captures) {
			while (first < regions.size && regions[first].second <= capture.startByte / 2) first++
			var region = first
			while (region < regions.size && regions[region].first < capture.endByte / 2) ofRegions[region++].add(capture)
		}

		val spans = regions.mapIndexed { i, (start, end) -> spansOf(ofRegions[i], start, end) }
		for (placed in captures) (placed.capture as? TreeSitterQueryCapture?)?.recycle()
		return spans
	}

	/** Gives all captures from [startIndex] to [endIndex] to [use], which tells whether it keeps the capture. */
	private inline fun query(
		startIndex: Int,
		endIndex: Int,
		crossinline use: (TSQueryCapture) -> Boolean,
	) {
		// An end of 0 would be no end
		if (endIndex == 0) return
		TSQueryCursor.create().use { cursor ->
			cursor.setByteRange(startIndex * 2, endIndex * 2)
			cursor.safeExecQueryCursor(
				query = languageSpec.tsQuery,
				tree = tree,
				recycleNodeAfterUse = true,
				matchCondition = { !isStale },
				debugLogging = false,
				debugName = "LineSpansGenerator.query()",
			) { match ->
				if (languageSpec.queryPredicator.doPredicate(languageSpec.predicates, text, match)) {
					for (capture in match.captures) {
						if (!use(capture)) (capture as? TreeSitterQueryCapture?)?.recycle()
					}
				}
			}
		}
	}

	/** The first capture that gives the [definition] a style after the one that found it, or -1. */
	private fun findHighlight(definition: TsScopedVariables.ScopedVariable): Int {
		val start = definition.startIndex
		val end = start + definition.name.length
		var found = -1
		var isAfter = false
		query(start, end) { capture ->
			if (found == -1 && capture.node.startByte / 2 == start && capture.node.endByte / 2 == end) {
				val index = capture.index
				if (index in languageSpec.localsDefinitionIndices) {
					isAfter = index == definition.definitionPattern
				} else if (isAfter && languageSpec.isStyled(index) && index !in languageSpec.localsReferenceIndices) {
					found = index
				}
			}
			false
		}
		return found
	}

	private fun spansOf(
		captures: List<PlacedCapture>,
		startIndex: Int,
		endIndex: Int,
	): MutableList<Span> {
		val list = mutableListOf<Span>()
		var lastIndex = 0
		val containers = ContainerStyles(theme.normalTextStyle)

		for (placed in captures) {
			val capture = placed.capture
			val startByte = placed.startByte
			val endByte = placed.endByte
			val start = (startByte / 2 - startIndex).coerceAtLeast(0)
			val pattern = capture.index
			// Do not add span for overlapping regions and out-of-bounds regions
			if (start >= lastIndex) {
				containers.forEachPart(lastIndex, start) { column, partStyle -> list.add(SpanFactory.obtain(column, partStyle)) }
				lastIndex = start
				var style = 0L
				if (capture.index in languageSpec.localsReferenceIndices) {
					val kind = languageSpec.localsKindOf(pattern)
					val def =
						scopedVariables.findDefinition(
							startByte / 2,
							endByte / 2,
							text.substring(startByte / 2, endByte / 2),
							kind,
						)
					val highlight = def?.highlightPattern(::findHighlight) ?: -1
					if (highlight != -1) {
						// A use can look different from the definition: a call of a static method is italic
						if (kind != null) style = theme.resolveStyleForPattern(pattern)
						if (style == 0L) style = theme.resolveStyleForPattern(highlight)
					}
					// This reference can not be resolved to its definition
					// but it can have its own fallback color by other captures
					// so continue to next capture
					if (style == 0L) {
						continue
					}
				}
				if (style == 0L) {
					style = theme.resolveStyleForPattern(capture.index)
				}
				if (style == 0L) {
					style = theme.normalTextStyle
				}
				val end = (endByte / 2 - startIndex).coerceAtMost(endIndex)
				if (pattern in languageSpec.containerIndices) {
					containers.enter(end, style)
				} else {
					list.addAll(createSpans(capture, start, end, style, text.substring(startIndex + start, minOf(endIndex, endByte / 2))))
					lastIndex = end
				}
			}
		}

		val length = endIndex - startIndex
		containers.forEachPart(lastIndex, length) { column, partStyle -> list.add(SpanFactory.obtain(column, partStyle)) }
		lastIndex = maxOf(lastIndex, length)
		if (lastIndex != endIndex) {
			list.add(emptySpan(lastIndex))
		}
		if (list.isEmpty()) {
			list.add(emptySpan(0))
		}
		return applyDecorations(list, startIndex, endIndex)
	}

	// ---------------------------------------------------------------------------
	// Plugin editor decorations
	//
	// After the base (tree-sitter) spans for a region are built, every registered
	// EditorDecorationProvider is given the region and returns additive, foreground-only color
	// spans, which are merged in here. The IDE is feature-agnostic — it knows nothing about what a
	// provider decorates (brackets, indent guides, markers, ...). Providers run on this analyze
	// thread and receive the full document content so they can use context outside the region.
	// ---------------------------------------------------------------------------

	private fun applyDecorations(
		list: MutableList<Span>,
		startIndex: Int,
		endIndex: Int,
	): MutableList<Span> {
		val providers = EditorDecorationRegistry.providers()
		if (providers.isEmpty() || endIndex <= startIndex) return list

		val isDark = EditorDecorationRegistry.isDark
		var decorations: ArrayList<DecorationSpan>? = null
		for (provider in providers) {
			val spans =
				try {
					provider.decorate(text, startIndex, endIndex, isDark)
				} catch (t: Throwable) {
					Log.e(TAG, "Editor decoration provider failed", t)
					continue
				}
			if (spans.isEmpty()) continue
			(decorations ?: ArrayList<DecorationSpan>().also { decorations = it }).addAll(spans)
		}

		val decos = decorations ?: return list
		return mergeDecorations(list, startIndex, endIndex, decos)
	}

	/**
	 * Merges additive, foreground-only decoration spans into [list]: overrides only the foreground
	 * color of the covered characters while preserving every base style underneath, and keeps the
	 * strictly-ascending, non-overlapping span ordering the renderer requires. Decoration offsets are
	 * absolute; they are clipped to the region and converted to line-relative columns.
	 */
	private fun mergeDecorations(
		list: MutableList<Span>,
		startIndex: Int,
		endIndex: Int,
		decorations: List<DecorationSpan>,
	): MutableList<Span> {
		val lineLen = endIndex - startIndex

		// Snapshot of the base styles, used to restore the original style after each decorated range.
		val base = TreeMap<Int, Long>()
		for (s in list) base.putIfAbsent(s.column, s.style)
		val defaultStyle = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)

		fun baseStyleAt(col: Int): Long = base.floorEntry(col)?.value ?: defaultStyle

		val result = TreeMap<Int, Span>()
		for (s in list) result.putIfAbsent(s.column, s)

		for (d in decorations) {
			val s = (d.start - startIndex).coerceAtLeast(0)
			val e = (d.end - startIndex).coerceAtMost(lineLen)
			if (e <= s) continue

			// Override the foreground at the range start and at every span boundary inside it, so the
			// color survives base-style changes within the range. Base style (bold/etc.) is preserved.
			var coveredStart = false
			for (col in result.subMap(s, true, e, false).keys.toList()) {
				result[col] = coloredSpan(col, result[col]!!.style, d.argb)
				if (col == s) coveredStart = true
			}
			if (!coveredStart) {
				result[s] = coloredSpan(s, baseStyleAt(s), d.argb)
			}
			// Resume the underlying style right after the range, unless a span already begins there.
			if (e < lineLen && !result.containsKey(e)) {
				result[e] = SpanFactory.obtain(e, baseStyleAt(e))
			}
		}

		return ArrayList(result.values)
	}

	private fun coloredSpan(
		column: Int,
		style: Long,
		argb: Int,
	): Span {
		val span = SpanFactory.obtain(column, style)
		span.setSpanExt(SpanExtAttrs.EXT_COLOR_RESOLVER, SpanConstColorResolver(argb, 0))
		return span
	}

	private fun createSpans(
		capture: TSQueryCapture,
		startColumn: Int,
		endColumn: Int,
		style: Long,
		covered: CharSequence,
	): List<Span> {
		val spans = spanFactory.createSpans(capture, startColumn, style, covered)
		if (spans.size > 1) {
			var prevCol = spans[0].column
			if (prevCol > endColumn) {
				throw IndexOutOfBoundsException("Span's column is out of bounds! column=$prevCol, endColumn=$endColumn")
			}
			for (i in 1..spans.lastIndex) {
				val col = spans[i].column
				if (col <= prevCol) {
					throw IllegalStateException("Spans must not overlap! prevCol=$prevCol, col=$col")
				}
				if (col > endColumn) {
					throw IndexOutOfBoundsException("Span's column is out of bounds! column=$col, endColumn=$endColumn")
				}
				prevCol = col
			}
		}
		return spans
	}

	private fun emptySpan(column: Int): Span = SpanFactory.obtain(column, TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL))

	override fun adjustOnInsert(
		start: CharPosition,
		end: CharPosition,
	) {
		moveLines(end.line - start.line)
		cache.adjustOnInsert(start, end)
	}

	override fun adjustOnDelete(
		start: CharPosition,
		end: CharPosition,
	) {
		moveLines(start.line - end.line)
		cache.adjustOnDelete(start, end)
	}

	/**
	 * The editor measures the changed lines after telling the spans of a change, but before it tells the
	 * analyzer. Without the new count the added lines would be out of range until then.
	 */
	private fun moveLines(lineDiff: Int) {
		lineCount += lineDiff
		markStale()
	}

	override fun read() =
		object : Spans.Reader {
			private var spans = mutableListOf<Span>()

			override fun moveToLine(line: Int) {
				spans = getSpansForLine(line)
			}

			override fun getSpanCount() = spans.size

			override fun getSpanAt(index: Int) = spans[index]

			override fun getSpansOnLine(line: Int): MutableList<Span> = ArrayList(getSpansForLine(line))

			private fun getSpansForLine(line: Int): MutableList<Span> {
				// Never empty: the editor draws a line from its first span.
				if (line !in 0..<lineCount) return mutableListOf(emptySpan(0))

				val shown = cache[line]
				if (shown?.isCurrent == true) return shown.spans

				// The text changed since the tree was made, so the generator that is made for the change does this
				if (!isStale) analyzeChunk(line / CHUNK_LINES)
				return shown?.spans ?: mutableListOf(emptySpan(0))
			}
		}

	/** Makes the spans of the lines around the one that is asked for as well, which are likely needed next. */
	private fun analyzeChunk(chunk: Int) {
		if (!calculatingChunks.add(chunk)) return
		val requestedVersion = contentVersion.get()

		scope.launch {
			try {
				val first = chunk * CHUNK_LINES
				val lines = (first until minOf(first + CHUNK_LINES, text.lineCount)).filter { cache[it]?.isCurrent != true }
				if (lines.isEmpty() || requestedVersion != contentVersion.get()) return@launch

				val spans = captureRegions(lines.map { text.startOf(it) to text.endOf(it) })
				for ((i, line) in lines.withIndex()) {
					if (requestedVersion != contentVersion.get() || !cache.put(line, spans[i], by = this@LineSpansGenerator)) break
				}
				if (cache.hasChangedLines) scheduleRefresh()
			} catch (e: Exception) {
				Log.e(TAG, "Error processing spans for lines of chunk $chunk", e)
			} finally {
				calculatingChunks.remove(chunk)
			}
		}
	}

	/**
	 * Groups redraw requests together to avoid overloading the UI thread.
	 */
	private fun scheduleRefresh() {
		if (!isRefreshScheduled.compareAndSet(false, true)) return

		mainHandler.postDelayed({
			isRefreshScheduled.set(false)
			if (cache.hasChangedLines) requestRedraw(ChangedLines(cache))
		}, REDRAW_DEBOUNCE_DELAY_MS)
	}

	override fun supportsModify() = false

	override fun modify(): Spans.Modifier = throw UnsupportedOperationException()

	override fun getLineCount() = lineCount
}
