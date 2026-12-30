package dev.mutwakil.androidide.git.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** A color of the icons of the IntelliJ Platform, in its light and dark themes. */
enum class IconColor(
	light: Long,
	dark: Long,
) {
	BLUE(0xFF3574F0, 0xFF548AF7),
	BLUE_FILL(0xFFE7EFFD, 0xFF25324D),
	FILL(0xFFEBECF0, 0xFF43454A),
	GREEN(0xFF55A76A, 0xFF57965C),
	KOTLIN(0xFF834DF0, 0xFFA571E6),
	ORANGE(0xFFE66D17, 0xFFC77D55),
	ORANGE_FILL(0xFFFFF4EB, 0xFF45322B),
	PURPLE(0xFF834DF0, 0xFFB589EC),
	PURPLE_FILL(0xFFFAF5FF, 0xFF2F2936),
	RED(0xFFE55765, 0xFFDB5C5C),
	RED_FILL(0xFFFFF7F7, 0xFF5E3838),
	RED_STROKE(0xFFDB3B4B, 0xFFDB5C5C),
	STROKE(0xFF6C707E, 0xFFCED0D6),
	STROKE_DISABLED(0xFFA8ADBD, 0xFF6F737A),
	STROKE_SOFT(0xFF818594, 0xFFB4B8BF),
	WARNING_MARK(0xFFFFFFFF, 0xFF5E4D33),
	WHITE(0xFFFFFFFF, 0xFFFFFFFF),
	YELLOW(0xFFFFAF0F, 0xFFF2C55C),
	;

	private val light = Color(light)
	private val dark = Color(dark)

	fun of(isDark: Boolean): Color = if (isDark) dark else light
}

/** A path of a [GitIcon], in the format of the paths of SVG. */
@Immutable
class IconPath(
	val data: String,
	val fill: IconColor? = null,
	val stroke: IconColor? = null,
	val strokeWidth: Float = 1f,
	val evenOdd: Boolean = false,
	val roundCap: Boolean = false,
	val roundJoin: Boolean = false,
)

/** An icon of 16 by 16, with colors for the light and the dark theme. */
@Immutable
class GitIcon(
	private vararg val paths: IconPath,
) {
	private val light by lazy(LazyThreadSafetyMode.PUBLICATION) { draw(isDark = false) }
	private val dark by lazy(LazyThreadSafetyMode.PUBLICATION) { draw(isDark = true) }

	fun vector(isDark: Boolean): ImageVector = if (isDark) dark else light

	private fun draw(isDark: Boolean): ImageVector {
		val builder = ImageVector.Builder(defaultWidth = 16.dp, defaultHeight = 16.dp, viewportWidth = 16f, viewportHeight = 16f)
		for (path in paths) {
			builder.addPath(
				pathData = addPathNodes(path.data),
				pathFillType = if (path.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
				fill = path.fill?.let { SolidColor(it.of(isDark)) },
				stroke = path.stroke?.let { SolidColor(it.of(isDark)) },
				strokeLineWidth = if (path.stroke != null) path.strokeWidth else 0f,
				strokeLineCap = if (path.roundCap) StrokeCap.Round else StrokeCap.Butt,
				strokeLineJoin = if (path.roundJoin) StrokeJoin.Round else StrokeJoin.Miter,
			)
		}
		return builder.build()
	}
}
