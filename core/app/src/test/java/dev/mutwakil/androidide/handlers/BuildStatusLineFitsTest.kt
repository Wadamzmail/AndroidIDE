package dev.mutwakil.androidide.handlers

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The status line has a fixed height, so its longest texts must shrink to fit it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h700dp-xhdpi", application = Application::class)
class BuildStatusLineFitsTest {
	@Test
	fun `long status texts are not cut off at 1x font scale`() = assertFits(1f)

	@Test
	fun `long status texts are not cut off at 2x font scale`() = assertFits(2f)

	private fun assertFits(fontScale: Float) {
		RuntimeEnvironment.setFontScale(fontScale)
		val app = RuntimeEnvironment.getApplication()
		val context =
			ContextThemeWrapper(
				app.createConfigurationContext(app.resources.configuration),
				com.google.android.material.R.style.Theme_Material3_DayNight,
			)
		val root = LayoutInflater.from(context).inflate(R.layout.layout_editor_build_status, null)
		val status = root.findViewById<TextView>(R.id.statusText)
		val density = context.resources.displayMetrics.density

		for (text in TEXTS) {
			status.text = text
			// The second pass lays the text out at the size chosen in the first.
			repeat(2) {
				root.measure(exactly(360 * density), exactly(56 * density))
				root.layout(0, 0, root.measuredWidth, root.measuredHeight)
			}
			val layout = status.layout
			assertWithMessage(text).that(layout.getEllipsisCount(layout.lineCount - 1)).isEqualTo(0)
			assertWithMessage(text).that(layout.height).isAtMost(status.height)
		}
	}

	private fun exactly(size: Float) = View.MeasureSpec.makeMeasureSpec(size.toInt(), View.MeasureSpec.EXACTLY)

	private companion object {
		val TEXTS =
			listOf(
				"Configure project :app",
				"Indexing classes: 47%, less than a minute left",
				"Preparing libraries: step 1,234 of about 2,600, 12:34 elapsed (first run)",
			)
	}
}
