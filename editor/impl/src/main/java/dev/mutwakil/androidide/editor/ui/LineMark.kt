package dev.mutwakil.androidide.editor.ui

import android.graphics.drawable.Drawable
import io.github.rosemoe.sora.lang.styling.color.ResolvableColor
import io.github.rosemoe.sora.lang.styling.line.LineAnchorStyle
import io.github.rosemoe.sora.lang.styling.line.LineBackground
import io.github.rosemoe.sora.lang.styling.line.LineGutterBackground
import io.github.rosemoe.sora.lang.styling.line.LineSideIcon

/**
 * The color behind a line and the icon beside it that are not from its language, as the styles of a
 * language are made anew with each of its analyses.
 */
class LineMark(
	private val color: ResolvableColor,
	private val icon: Drawable? = null,
) {
	internal val hasIcon get() = icon != null

	internal fun <T : LineAnchorStyle> styleOf(
		line: Int,
		type: Class<T>,
	): T? =
		when (type) {
			LineBackground::class.java -> LineBackground(line, color)
			LineGutterBackground::class.java -> LineGutterBackground(line, color)
			LineSideIcon::class.java -> icon?.let { LineSideIcon(line, it) }
			else -> null
		}?.let(type::cast)
}
