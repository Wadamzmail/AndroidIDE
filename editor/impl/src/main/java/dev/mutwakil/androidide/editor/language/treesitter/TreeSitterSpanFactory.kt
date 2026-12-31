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
import dev.mutwakil.androidide.editor.schemes.StyleDef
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
import org.slf4j.LoggerFactory

/**
 * [TsSpanFactory] for tree sitter languages.
 *
 * @author Akash Yadav
 */
class TreeSitterSpanFactory(
	private var query: TSQuery?,
	private var styles: Styles?,
	private var langScheme: LanguageScheme?,
) : DefaultSpanFactory() {
	companion object {
		private val log = LoggerFactory.getLogger(TreeSitterSpanFactory::class.java)

		@JvmStatic
		private val HEX_REGEX = "#\\b([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})\\b".toRegex()

		private val ESCAPE_REGEX = """\\(?:u[0-9a-fA-F]{4}|.)""".toRegex()

		/** A tag at the start of a line of a documentation comment, with the name after it if it takes one. */
		private val DOC_TAG_REGEX =
			"""^[\s/*]*(@\w+)(?:(?<=@param|@throws|@exception|@see)\s+(<[\w$]+>|[\w.$#]+))?""".toRegex()

		/** An inline tag of a documentation comment, as `{@link Name}`. */
		private val DOC_INLINE_TAG_REGEX =
			"""\{(@\w+)(?:(?<=@link|@linkplain|@value)\s+([\w.$#]+))?""".toRegex()

		/**
		 * The parts of [text] that have a color of their own, in order, with those colors: escape sequences, the
		 * tags of a documentation comment, and the names after those. A color of 0 leaves them as the text around.
		 */
		internal fun coloredParts(
			text: CharSequence,
			escape: Int = 0,
			docTag: Int = 0,
			docTagValue: Int = 0,
		): List<Pair<IntRange, Int>> {
			val parts = mutableListOf<Pair<IntRange, Int>>()
			if (escape != 0) ESCAPE_REGEX.findAll(text).mapTo(parts) { it.range to escape }
			if (docTag != 0 || docTagValue != 0) {
				val tags = listOfNotNull(DOC_TAG_REGEX.find(text)) + DOC_INLINE_TAG_REGEX.findAll(text)
				for (tag in tags) {
					if (docTag != 0) parts += tag.groups[1]!!.range to docTag
					tag.groups[2]?.takeIf { docTagValue != 0 }?.let { parts += it.range to docTagValue }
				}
			}
			return parts.sortedBy { it.first.first }
		}
	}

	override fun close() {
		query = null
		styles = null
		langScheme = null
	}

	override fun createSpans(
		capture: TSQueryCapture,
		column: Int,
		spanStyle: Long,
		text: CharSequence,
	): List<Span> {
		val plain = super.createSpans(capture, column, spanStyle, text)
		if (text.isEmpty()) return plain
		val name = query?.getCaptureNameForId(capture.index) ?: return plain
		val styleDef = langScheme?.getStyles()?.get(name) ?: return plain

		if (styleDef.underlineSourceLocation) {
			val range =
				StackFrameLocator.sourceLocationRange(text.toString())
					?: return plain
			return underlinedSpans(column, spanStyle, range, text.lastIndex, EditorColor(styleDef.fg))
		}

		val results = if (styleDef.maybeHexColor) HEX_REGEX.findAll(text) else emptySequence()
		val spans = mutableListOf<Span>()
		var s = -1
		var e = -1
		results.forEach { result ->
			if (e != -1 && e + 1 < result.range.first) {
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
			return partSpans(name, styleDef, column, spanStyle, text).ifEmpty { plain }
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

	/** Spans for all of [text], or none if no part of it has a color of its own. */
	private fun partSpans(
		name: String,
		styleDef: StyleDef,
		column: Int,
		spanStyle: Long,
		text: CharSequence,
	): List<Span> {
		val spans = mutableListOf<Span>()
		var end = 0
		val styles = langScheme?.getStyles().orEmpty()
		val parts =
			coloredParts(
				text,
				escape = styleDef.escape,
				docTag = styles["$name.tag"]?.fg ?: 0,
				docTagValue = styles["$name.tag.value"]?.fg ?: 0,
			)
		for ((range, color) in parts) {
			if (range.first > end) spans.add(SpanFactory.obtain(column + end, spanStyle))
			spans.add(SpanFactory.obtain(column + range.first, styleDef.makeStyle(color)))
			end = range.last + 1
		}
		if (spans.isNotEmpty() && end < text.length) spans.add(SpanFactory.obtain(column + end, spanStyle))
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
