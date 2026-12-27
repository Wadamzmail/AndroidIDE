package dev.mutwakil.androidide.layouteditor.editor

import android.app.Activity
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.drawerlayout.widget.DrawerLayout
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DesignEditorDrawerTest {
	private val namespace = """xmlns:android="http://schemas.android.com/apk/res/android""""
	private val full = """android:layout_width="match_parent" android:layout_height="match_parent""""

	/** Shows the layout in an activity, so that what the views throw while they are laid out fails the test. */
	private fun show(xml: String): ViewGroup {
		val controller = Robolectric.buildActivity(Activity::class.java)
		controller.get().setTheme(com.google.android.material.R.style.Theme_Material3_DayNight)
		val activity = controller.setup().get()
		val editor = DesignEditor(activity)
		activity.setContentView(editor)
		editor.loadLayoutFromParser(ConvertImportedXml(xml).getXmlConverted(activity)!!)
		shadowOf(Looper.getMainLooper()).idle()
		editor.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
		editor.layout(0, 0, 400, 800)
		return editor.getChildAt(0) as ViewGroup
	}

	private fun navigationView(gravity: String) =
		"""<com.google.android.material.navigation.NavigationView android:layout_width="wrap_content"
			android:layout_height="match_parent" android:layout_gravity="$gravity" />"""

	private fun drawerLayout(vararg gravities: String) =
		show(
			"""<androidx.drawerlayout.widget.DrawerLayout $namespace $full><LinearLayout $full />
			${gravities.joinToString("", transform = ::navigationView)}</androidx.drawerlayout.widget.DrawerLayout>""",
		) as DrawerLayout

	private fun gravityOf(view: View) = (view.layoutParams as DrawerLayout.LayoutParams).gravity

	@Test
	fun `a drawer is closed, so that the content can be edited`() {
		val layout = drawerLayout("start", "end")
		val (start, end) = listOf(layout.getChildAt(1), layout.getChildAt(2))

		assertThat(gravityOf(start)).isEqualTo(Gravity.START)
		assertThat(gravityOf(end)).isEqualTo(Gravity.END)
		assertThat(start.right).isAtMost(0)
		assertThat(end.left).isAtLeast(layout.width)
	}

	@Test
	fun `a gravity that a drawer layout would throw for is not applied`() {
		val layout = drawerLayout("start", "left", "top")

		assertThat((1..3).map { gravityOf(layout.getChildAt(it)) })
			.containsExactly(Gravity.START, Gravity.NO_GRAVITY, Gravity.NO_GRAVITY)
	}

	@Test
	fun `a drawer layout without an exact size is shown`() {
		val root =
			show(
				"""<LinearLayout $namespace $full><androidx.drawerlayout.widget.DrawerLayout
				android:layout_width="wrap_content" android:layout_height="wrap_content"><LinearLayout $full />
				</androidx.drawerlayout.widget.DrawerLayout></LinearLayout>""",
			)

		assertThat(root.getChildAt(0).width).isGreaterThan(0)
	}
}
