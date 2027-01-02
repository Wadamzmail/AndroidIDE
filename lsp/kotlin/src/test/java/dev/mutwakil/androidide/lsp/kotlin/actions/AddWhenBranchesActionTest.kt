package dev.mutwakil.androidide.lsp.kotlin.actions

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.progress.ICancelChecker
import org.junit.Test

class AddWhenBranchesActionTest : KtLspTest() {
	private var files = 0

	/** Runs the action at the `|` of [marked] and applies its edits in order, as the editor does. */
	private fun run(marked: String): String {
		val source = marked.trimIndent()
		val caret = source.indexOf('|').also { check(it >= 0) }
		val text = source.removeRange(caret, caret + 1)
		val name = "Main${files++}.kt"
		createSourceFile(name, text)
		val path = env.sourceRoots.first().resolve(name)
		return AddWhenBranchesAction().computeEdits(env, path, caret, ICancelChecker.NOOP).fold(text) { result, edit ->
			result.replaceRange(edit.range.start.index, edit.range.end.index, edit.newText)
		}
	}

	private fun assertBecomes(
		marked: String,
		expected: String,
	) = assertThat(run(marked)).isEqualTo(expected.trimIndent())

	private fun assertUnchanged(marked: String) = assertBecomes(marked, marked.trimIndent().replace("|", ""))

	@Test
	fun `adds the entries an enum has left`() =
		assertBecomes(
			"""
			package p
			enum class Color { RED, GREEN, `in` }
			fun f(c: Color) = when (c) {
				Color.RED -> 1|
			}
			""",
			"""
			package p
			enum class Color { RED, GREEN, `in` }
			fun f(c: Color) = when (c) {
				Color.RED -> 1
				Color.GREEN -> TODO()
				Color.`in` -> TODO()
			}
			""",
		)

	@Test
	fun `checks the type of a sealed subclass, but not of an object`() =
		assertBecomes(
			"""
			package p
			sealed interface State {
				class Loaded<T>(val value: T) : State
				data object Loading : State
			}
			fun f(s: State?) {
				wh|en (s) {}
			}
			""",
			"""
			package p
			sealed interface State {
				class Loaded<T>(val value: T) : State
				data object Loading : State
			}
			fun f(s: State?) {
				when (s) {
					is State.Loaded<*> -> TODO()
					State.Loading -> TODO()
					null -> TODO()
				}
			}
			""",
		)

	@Test
	fun `adds the other boolean`() =
		assertBecomes(
			"""
			fun f(b: Boolean) = when (b) { true -> 1| }
			""",
			"""
			fun f(b: Boolean) = when (b) { true -> 1
				false -> TODO()
			}
			""",
		)

	@Test
	fun `adds else where no list of cases would do`() =
		assertBecomes(
			"""
			fun f(n: Int) = when (n) {
			    1 -> "one" // first
			    |
			}
			""",
			"""
			fun f(n: Int) = when (n) {
			    1 -> "one" // first
			    else -> TODO()
			}
			""",
		)

	@Test
	fun `imports the class of a case from another package`() {
		createSourceFile("Other.kt", "package other\nenum class Color { RED, GREEN }\nval color = Color.RED")
		assertBecomes(
			"""
			package p

			import other.color

			fun f() = when (color) {|
			}
			""",
			"""
			package p

			import other.Color
			import other.color

			fun f() = when (color) {
				Color.RED -> TODO()
				Color.GREEN -> TODO()
			}
			""",
		)
	}

	@Test
	fun `uses the names the file imports`() {
		createSourceFile("Other.kt", "package other\nenum class Color { RED, GREEN, BLUE }")
		assertBecomes(
			"""
			package p

			import other.Color as Paint
			import other.Color.RED

			fun f(c: Paint) = when (c) {|
			}
			""",
			"""
			package p

			import other.Color as Paint
			import other.Color.RED

			fun f(c: Paint) = when (c) {
				RED -> TODO()
				Paint.GREEN -> TODO()
				Paint.BLUE -> TODO()
			}
			""",
		)
	}

	@Test
	fun `writes a class whose name is taken in full`() {
		createSourceFile("Other.kt", "package other\nenum class Color { RED }\nval color = Color.RED")
		assertBecomes(
			"""
			package p

			import other.color

			class Color

			fun f() = when (color) {|
			}
			""",
			"""
			package p

			import other.color

			class Color

			fun f() = when (color) {
				other.Color.RED -> TODO()
			}
			""",
		)
	}

	@Test
	fun `qualifies a class whose name a nearer declaration has`() {
		assertBecomes(
			"""
			package p
			enum class Color { RED }
			fun f(c: Color, Color: String) = when (c) {|}
			""",
			"""
			package p
			enum class Color { RED }
			fun f(c: Color, Color: String) = when (c) {
				p.Color.RED -> TODO()
			}
			""",
		)
		assertBecomes(
			"""
			package q
			enum class Color { RED }
			open class Base { val Color = "" }
			class A : Base() {
				fun f(c: q.Color) = when (c) {|}
			}
			""",
			"""
			package q
			enum class Color { RED }
			open class Base { val Color = "" }
			class A : Base() {
				fun f(c: q.Color) = when (c) {
					q.Color.RED -> TODO()
				}
			}
			""",
		)
	}

	@Test
	fun `keeps an alias in a type check though a parameter has its name`() {
		createSourceFile("Other.kt", "package other\nsealed interface State\nclass Loaded : State")
		assertBecomes(
			"""
			package p

			import other.Loaded as Ready
			import other.State

			fun f(s: State, Ready: String) = when (s) {|}
			""",
			"""
			package p

			import other.Loaded as Ready
			import other.State

			fun f(s: State, Ready: String) = when (s) {
				is Ready -> TODO()
			}
			""",
		)
	}

	@Test
	fun `writes a class in full when its alias is hidden`() {
		createSourceFile("Other.kt", "package other\nenum class Color { RED }")
		assertBecomes(
			"""
			package p

			import other.Color as Paint

			fun f(c: Paint, Paint: String) = when (c) {|}
			""",
			"""
			package p

			import other.Color as Paint

			fun f(c: Paint, Paint: String) = when (c) {
				other.Color.RED -> TODO()
			}
			""",
		)
	}

	@Test
	fun `falls back to else when a class without a package is hidden`() {
		assertBecomes(
			"enum class Color { RED }\nfun f(c: Color, Color: String) = when (c) {|}",
			"enum class Color { RED }\nfun f(c: Color, Color: String) = when (c) {\n\telse -> TODO()\n}",
		)
	}

	@Test
	fun `falls back to else when the package is hidden too`() {
		createSourceFile("Other.kt", "package other\nenum class Color { RED }")
		assertBecomes(
			"""
			package p

			import other.Color as Paint

			fun f(c: Paint, Paint: String, other: String) = when (c) {|}
			""",
			"""
			package p

			import other.Color as Paint

			fun f(c: Paint, Paint: String, other: String) = when (c) {
				else -> TODO()
			}
			""",
		)
	}

	@Test
	fun `imports a class that two star imports have`() {
		createSourceFile("A.kt", "package a\nenum class Color { RED }\nval color = Color.RED")
		createSourceFile("B.kt", "package b\nclass Color")
		assertBecomes(
			"""
			package p

			import a.*
			import b.*

			fun f() = when (color) {|}
			""",
			"""
			package p

			import a.*
			import a.Color
			import b.*

			fun f() = when (color) {
				Color.RED -> TODO()
			}
			""",
		)
	}

	@Test
	fun `uses the name of a single star import`() {
		createSourceFile("A.kt", "package a\nenum class Color { RED }\nval color = Color.RED")
		assertBecomes(
			"package p\n\nimport a.*\n\nfun f() = when (color) {|}",
			"package p\n\nimport a.*\n\nfun f() = when (color) {\n\tColor.RED -> TODO()\n}",
		)
	}

	@Test
	fun `imports a class whose name another file of the package has`() {
		createSourceFile("A.kt", "package a\nenum class Color { RED }\nval color = Color.RED")
		createSourceFile("Own.kt", "package p\nclass Color")
		assertBecomes(
			"package p\n\nimport a.*\n\nfun f() = when (color) {|}",
			"package p\n\nimport a.*\nimport a.Color\n\nfun f() = when (color) {\n\tColor.RED -> TODO()\n}",
		)
	}

	@Test
	fun `escapes a keyword in an import`() {
		createSourceFile("Other.kt", "package other.`when`\nenum class Color { RED }\nval color = Color.RED")
		assertThat(run("package p\n\nimport other.`when`.color\n\nfun f() = when (color) {|}"))
			.isEqualTo("package p\n\nimport other.`when`.Color\nimport other.`when`.color\n\nfun f() = when (color) {\n\tColor.RED -> TODO()\n}")
	}

	@Test
	fun `completes the inner when first, then the one around it`() {
		assertBecomes(
			"""
			fun f(a: Boolean, b: Boolean) = when (a) {
				true -> when (b) {
					true -> |1
				}
			}
			""",
			"""
			fun f(a: Boolean, b: Boolean) = when (a) {
				true -> when (b) {
					true -> 1
					false -> TODO()
				}
			}
			""",
		)
	}

	@Test
	fun `leaves a complete when alone`() {
		assertUnchanged("fun f(b: Boolean) = when (b) { true -> 1|; false -> 2 }")
		assertUnchanged("fun f(b: Int) = when (b) { 1 -> 1|; else -> 2 }")
		assertUnchanged("fun f(b: Int) = b|")
	}
}
