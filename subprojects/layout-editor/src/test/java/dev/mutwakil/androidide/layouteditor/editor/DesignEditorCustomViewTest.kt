package dev.mutwakil.androidide.layouteditor.editor

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import dev.mutwakil.androidide.layouteditor.editor.custom.CustomViewHost
import dev.mutwakil.androidide.layouteditor.editor.custom.designChildren
import dev.mutwakil.androidide.layouteditor.editor.custom.sourceTag
import dev.mutwakil.androidide.layouteditor.managers.IdManager
import dev.mutwakil.androidide.layouteditor.managers.UndoRedoManager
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

	private fun call(
		name: String,
		vararg arguments: Any,
	) {
		DesignEditor::class.java.declaredMethods
			.first { it.name == name }
			.apply { isAccessible = true }
			.invoke(editor, *arguments)
	}

	private fun removeAttribute(
		view: View,
		key: String,
	) = call("removeAttribute", view, key)

	@Test
	fun `a custom view is loaded, and reported as not built`() {
		load()

		assertThat(editor.hasUnavailableViews()).isTrue()
		assertThat(XmlLayoutGenerator().generate(editor, true)).contains("<dev.mutwakil.ui.MyCard")
	}

	@Test
	fun `removing an attribute keeps the custom view and its children`() {
		load()
		removeAttribute(card, "android:alpha")

		assertThat(card.designChildren).hasSize(1)
		val saved = XmlLayoutGenerator().generate(editor, true)
		assertThat(saved).contains("<dev.mutwakil.ui.MyCard")
		assertThat(saved).contains("<TextView")
		assertThat(saved).doesNotContain("alpha")
	}

	@Test
	fun `removing an attribute keeps a view that is inside a built custom view`() {
		load()
		val old = card
		val text = old.designChildren.single()
		old.removeView(text)
		val built = CustomViewHost(context, old.className) { LinearLayout(context) }
		built.sourceTag = old.sourceTag
		built.addView(text)
		(old.parent as ViewGroup).run {
			removeView(old)
			addView(built)
		}
		editor.viewAttributeMap[built] = editor.viewAttributeMap.remove(old)!!
		editor.viewAttributeMap[text]!!.putValue("android:alpha", "0.5")

		removeAttribute(text, "android:alpha")

		assertThat(built.designChildren).hasSize(1)
		assertThat(XmlLayoutGenerator().generate(editor, true)).contains("<TextView")
	}

	@Test
	fun `undo counts as a change that is not saved`() {
		editor.bindUndoRedoManager(UndoRedoManager(null, null))
		load()
		editor.updateUndoRedoHistory()
		removeAttribute(card, "android:alpha")
		editor.markAsSaved()

		editor.undo()

		assertThat(editor.isLayoutModified()).isTrue()
		assertThat(XmlLayoutGenerator().generate(editor, true)).contains("alpha")
	}

	@Test
	fun `the first view added to an empty layout can be undone`() {
		editor.bindUndoRedoManager(UndoRedoManager(null, null))
		editor.resetUndoRedoHistory()
		load()
		editor.updateUndoRedoHistory()

		editor.undo()
		assertThat(editor.childCount).isEqualTo(0)

		editor.redo()
		assertThat(XmlLayoutGenerator().generate(editor, true)).contains("<dev.mutwakil.ui.MyCard")
	}

	@Test
	fun `removing only an id counts as a change`() {
		editor.bindUndoRedoManager(UndoRedoManager(null, null))
		load()
		editor.viewAttributeMap[card]!!.putValue("android:id", "@+id/card")
		editor.markAsSaved()

		removeAttribute(card, "android:id")

		assertThat(editor.isLayoutModified()).isTrue()
	}

	@Test
	fun `deleting the only view counts as a change`() {
		editor.bindUndoRedoManager(UndoRedoManager(null, null))
		load()
		editor.markAsSaved()
		editor.removeAllViews()

		editor.updateUndoRedoHistory()

		assertThat(editor.isLayoutModified()).isTrue()
	}

	@Test
	fun `deleting a view releases the ids of what is hidden in it`() {
		val xml =
			"""
			<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
				android:layout_width="match_parent" android:layout_height="match_parent">
				<TextView android:layout_width="wrap_content" android:layout_height="wrap_content">
					<tag android:id="@+id/key" android:value="value" />
				</TextView>
			</LinearLayout>
			""".trimIndent()
		editor.loadLayoutFromParser(ConvertImportedXml(xml).getXmlConverted(context)!!)
		assertThat(IdManager.containsId("key")).isTrue()

		call("forgetView", editor.getChildAt(0).designChildren.single())

		assertThat(IdManager.containsId("key")).isFalse()
	}
}
