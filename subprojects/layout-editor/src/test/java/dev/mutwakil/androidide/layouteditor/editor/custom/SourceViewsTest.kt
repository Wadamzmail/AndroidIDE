package dev.mutwakil.androidide.layouteditor.editor.custom

import android.widget.LinearLayout
import com.google.android.material.card.MaterialCardView
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SourceViewsTest {
	@get:Rule
	val sources = TemporaryFolder()

	private val views by lazy { SourceViews(listOf(sources.root)) }

	private fun source(
		path: String,
		text: String,
	) = File(sources.root, path).apply {
		parentFile!!.mkdirs()
		writeText(text)
	}

	@Test
	fun `a Kotlin view is shown as what it extends`() {
		source(
			"a/b/Views.kt",
			"""
			package a.b
			import android.widget.LinearLayout
			/** class MyRow : Wrong() */
			class MyRow<T : Any> @JvmOverloads constructor(
				context: Context, attrs: AttributeSet? = null, val onClick: (Int) -> Unit = {},
			) : Clickable, LinearLayout(context, attrs) { }
			""".trimIndent(),
		)

		assertThat(views.superclassOf("a.b.MyRow")).isEqualTo(LinearLayout::class.java)
	}

	@Test
	fun `a Java view is followed through the project's classes`() {
		source("a/Card.java", "package a;\nimport a.base.*;\npublic class Card<T extends Object> extends BaseCard implements X { }")
		source("a/base/BaseCard.kt", "package a.base\nimport com.google.android.material.card.MaterialCardView as M\nopen class BaseCard : M {\n}")

		assertThat(views.superclassOf("a.Card")).isEqualTo(MaterialCardView::class.java)
	}

	@Test
	fun `a Kotlin file may leave out the start of its package or all of it`() {
		source("ui/Views.kt", "package a.b.ui\nimport android.widget.LinearLayout\nclass Short : LinearLayout(null)")
		source("Root.kt", "package a.b\nimport android.widget.LinearLayout\nclass Root : LinearLayout(null)")
		source("b/Root.kt", "package other.b\nclass Root")

		assertThat(views.superclassOf("a.b.ui.Short")).isEqualTo(LinearLayout::class.java)
		assertThat(views.superclassOf("a.b.Root")).isEqualTo(LinearLayout::class.java)
		assertThat(views.fileOf("c.b.Root")).isNull()
	}

	@Test
	fun `a Kotlin file can be in any directory`() {
		val file = source("custom/Views.kt", "package a.b\nimport android.widget.LinearLayout\nclass Other\nclass Row : LinearLayout(null)")
		source("custom/Rows.kt", "package c\nclass Row")

		assertThat(views.fileOf("a.b.Row")).isEqualTo(file)
		assertThat(views.fileOf("b.Row")).isNull()
		assertThat(views.superclassOf("a.b.Row")).isEqualTo(LinearLayout::class.java)
	}

	@Test
	fun `a view that only draws has no default`() {
		source("a/Dial.kt", "package a\nimport android.view.View\nclass Dial(c: Context) : View(c)\nclass Other : Loop()")
		source("a/Loop.kt", "package a\nopen class Loop : Loop()")

		assertThat(views.superclassOf("a.Dial")).isNull()
		assertThat(views.superclassOf("a.Other")).isNull()
		assertThat(views.superclassOf("a.Missing")).isNull()
		assertThat(views.fileOf("a.Dial")!!.name).isEqualTo("Dial.kt")
	}
}
