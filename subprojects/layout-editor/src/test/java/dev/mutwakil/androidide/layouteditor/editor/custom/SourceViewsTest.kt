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
	fun `a view that only draws has no default`() {
		source("a/Dial.kt", "package a\nimport android.view.View\nclass Dial(c: Context) : View(c)\nclass Other : Loop()")
		source("a/Loop.kt", "package a\nopen class Loop : Loop()")

		assertThat(views.superclassOf("a.Dial")).isNull()
		assertThat(views.superclassOf("a.Other")).isNull()
		assertThat(views.superclassOf("a.Missing")).isNull()
		assertThat(views.fileOf("a.Dial")!!.name).isEqualTo("Dial.kt")
	}
}
