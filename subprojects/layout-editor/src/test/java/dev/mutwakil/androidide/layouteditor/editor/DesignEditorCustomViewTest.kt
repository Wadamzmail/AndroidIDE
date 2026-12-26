package dev.mutwakil.androidide.layouteditor.editor

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import dev.mutwakil.androidide.layouteditor.editor.custom.CustomViewHost
import dev.mutwakil.androidide.layouteditor.editor.custom.designChildren
import dev.mutwakil.androidide.layouteditor.tools.XmlLayoutGenerator
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DesignEditorCustomViewTest {
	private val context: Context =
		ContextThemeWrapper(
			RuntimeEnvironment.getApplication(),
			com.google.android.material.R.style.Theme_Material3_DayNight,
		)

	private val editor = DesignEditor(context)

	private fun load() {
		val xml =
			"""
			<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
				android:layout_width="match_parent" android:layout_height="match_parent">
				<dev.mutwakil.ui.MyCard android:layout_width="match_parent" android:layout_height="wrap_content"
					android:alpha="0.5">
					<TextView android:layout_width="wrap_content" android:layout_height="wrap_content" />
				</dev.mutwakil.ui.MyCard>
			</FrameLayout>
			""".trimIndent()
		editor.loadLayoutFromParser(ConvertImportedXml(xml).getXmlConverted(context)!!)
	}

	private val card: CustomViewHost
		get() = editor.getChildAt(0).designChildren.single() as CustomViewHost

	@Test
	fun `a custom view is loaded, and reported as not built`() {
		load()

		assertThat(editor.hasUnavailableViews()).isTrue()
		assertThat(XmlLayoutGenerator().generate(editor, true)).contains("<dev.mutwakil.ui.MyCard")
	}

	@Test
	fun `removing an attribute keeps the custom view and its children`() {
		load()
		DesignEditor::class.java
			.getDeclaredMethod("removeAttribute", android.view.View::class.java, String::class.java)
			.apply { isAccessible = true }
			.invoke(editor, card, "android:alpha")

		assertThat(card.designChildren).hasSize(1)
		val saved = XmlLayoutGenerator().generate(editor, true)
		assertThat(saved).contains("<dev.mutwakil.ui.MyCard")
		assertThat(saved).contains("<TextView")
		assertThat(saved).doesNotContain("alpha")
	}
}
