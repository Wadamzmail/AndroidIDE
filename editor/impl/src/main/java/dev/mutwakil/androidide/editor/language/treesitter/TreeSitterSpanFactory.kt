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
 */

package dev.mutwakil.androidide.editor.language.treesitter

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import dev.mutwakil.androidide.editor.schemes.LanguageScheme
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryCapture
import dev.mutwakil.androidide.utils.StackFrameLocator
import dev.mutwakil.androidide.utils.parseHexColor
import io.github.rosemoe.sora.editor.ts.spans.DefaultSpanFactory
import io.github.rosemoe.sora.editor.ts.spans.TsSpanFactory
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.color.EditorColor
import io.github.rosemoe.sora.lang.styling.color.ResolvableColor
import io.github.rosemoe.sora.lang.styling.span.SpanConstColorResolver
import io.github.rosemoe.sora.lang.styling.span.SpanExtAttrs
import io.github.rosemoe.sora.text.ContentReference
import org.slf4j.LoggerFactory

/**
 * [TsSpanFactory] for tree sitter languages.
 *
 * @author Akash Yadav
 */
class TreeSitterSpanFactory(
	private var content: ContentReference?,
	private var query: TSQuery?,
	private var styles: Styles?,
	private var langScheme: LanguageScheme?,
) : DefaultSpanFactory() {
	companion object {
		private val log = LoggerFactory.getLogger(TreeSitterSpanFactory::class.java)

		@JvmStatic
		private val HEX_REGEX = "#\\b([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})\\b".toRegex()

		private val ESCAPE_REGEX = """\\(?:u[0-9a-fA-F]{4}|.)""".toRegex()

		/** The parts of [text] in order, all of it, each with whether it is an escape sequence. */
		internal fun splitEscapes(text: CharSequence): List<Pair<IntRange, Boolean>> {
			val parts = mutableListOf<Pair<IntRange, Boolean>>()
			var next = 0
			for (escape in ESCAPE_REGEX.findAll(text)) {
				if (escape.range.first > next) parts += (next until escape.range.first) to false
				parts += escape.range to true
				next = escape.range.last + 1
			}
			if (next < text.length) parts += (next until text.length) to false
			return parts
		}
	}

	override fun close() {
		content = null
		query = null
		styles = null
		langScheme = null
	}

	override fun createSpans(
		capture: TSQueryCapture,
		column: Int,
		spanStyle: Long,
	): List<Span> {
		val content = this.content?.reference ?: return super.createSpans(capture, column, spanStyle)
		val query = this.query ?: return super.createSpans(capture, column, spanStyle)
		val langScheme = this.langScheme ?: return super.createSpans(capture, column, spanStyle)

		val captureName = query.getCaptureNameForId(capture.index)
		val styleDef = langScheme.getStyles()[captureName]
		if (styleDef == null || (!styleDef.maybeHexColor && !styleDef.underlineSourceLocation && styleDef.escape == 0)) {
			return super.createSpans(capture, column, spanStyle)
		}

		val (start, end) =
			content.indexer.run {
				getCharPosition(capture.node.startByte / 2) to getCharPosition(capture.node.endByte / 2)
			}

		if (start.line != end.line || start.column != column) {
			// A HEX color or an escape sequence can only be on a single line
			return super.createSpans(capture, column, spanStyle)
		}

		val text = content.subContent(start.line, start.column, end.line, end.column)
		if (styleDef.underlineSourceLocation) {
			val range =
				StackFrameLocator.sourceLocationRange(text.toString())
					?: return super.createSpans(capture, column, spanStyle)
			return underlinedSpans(column, spanStyle, range, text.lastIndex, EditorColor(styleDef.fg))
		}

		val results = if (styleDef.maybeHexColor) HEX_REGEX.findAll(text) else emptySequence()
		val spans = mutableListOf<Span>()
		var s = -1
		var e = -1
		results.forEach { result ->
			if (e != -1 && e < result.range.first) {
				// there is some interval between previous color span
				// and this color span
				// fill the gap
				spans.add(Span.obtain(column + e + 1, spanStyle))
			}

			if (s == -1) {
				s = result.range.first
			}
			e = result.range.last

			val color =
				try {
					parseHexColor(result.groupValues[1]).toInt()
				} catch (e: Exception) {
					log.error("An error occurred parsing hex color. text={}", text, e)
					return@forEach
				}

			val textColor =
				if (ColorUtils.calculateLuminance(color) > 0.5f) {
					Color.BLACK
				} else {
					Color.WHITE
				}

			val col = column + result.range.first
			val span =
				SpanFactory.obtain(
					col,
					styleDef.makeStaticStyle(),
				)

			span.setSpanExt(SpanExtAttrs.EXT_COLOR_RESOLVER, SpanConstColorResolver(textColor, color))

			spans.add(span)
		}

		if (spans.isEmpty()) {
			if (styleDef.escape == 0) return super.createSpans(capture, column, spanStyle)
			val escapeStyle = styleDef.makeStyle(styleDef.escape)
			return splitEscapes(text)
				.map { (range, isEscape) -> SpanFactory.obtain(column + range.first, if (isEscape) escapeStyle else spanStyle) }
				.ifEmpty { super.createSpans(capture, column, spanStyle) }
		}

		// make sure that the default style is used for unmatched regions
		if (s != 0) {
			spans.add(0, SpanFactory.obtain(column, spanStyle))
		}

		if (e != text.lastIndex) {
			spans.add(SpanFactory.obtain(column + e + 1, spanStyle))
		}

		return spans
	}

	private fun underlinedSpans(
		column: Int,
		spanStyle: Long,
		range: IntRange,
		lastIndex: Int,
		color: ResolvableColor,
	): List<Span> {
		val spans = mutableListOf<Span>()
		if (range.first > 0) {
			spans.add(SpanFactory.obtain(column, spanStyle))
		}
		spans.add(SpanFactory.obtain(column + range.first, spanStyle).also { it.setUnderlineColor(color) })
		if (range.last < lastIndex) {
			spans.add(SpanFactory.obtain(column + range.last + 1, spanStyle))
		}
		return spans
	}
}
