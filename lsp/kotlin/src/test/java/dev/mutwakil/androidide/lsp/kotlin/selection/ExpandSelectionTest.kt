package dev.mutwakil.androidide.lsp.kotlin.selection

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.ExpandSelectionParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Path

class ExpandSelectionTest : KtLspTest() {
	private var files = 0

	/** Every selection the command goes through, starting with the caret at the `|` of [marked]. */
	private fun steps(marked: String): List<String> {
		val source = marked.trimIndent()
		val caret = source.indexOf('|')
		val text = source.removeRange(caret, caret + 1)
		val path = Path.of(createSourceFile("Select${files++}.kt", text).virtualFile.path)
		return generateSequence(Range(Position(0, 0, caret), Position(0, 0, caret))) { selection ->
			runBlocking { context(env) { expandSelectionOf(ExpandSelectionParams(path, selection)) } }
				.takeIf { it.start.index != selection.start.index || it.end.index != selection.end.index }
		}.drop(1).map { text.substring(it.start.index, it.end.index) }.toList()
	}

	@Test
	fun `grows from a name to the file`() {
		val function = "fun f() {\n\tprintln(user.name)\n\tdone()\n}"
		val file = "$function\nval x = 1"
		assertThat(steps(file.replace("name", "na|me")))
			.containsExactly(
				"name",
				"user.name",
				"(user.name)",
				"println(user.name)",
				"println(user.name)\n\tdone()",
				"{\n\tprintln(user.name)\n\tdone()\n}",
				function,
				file,
			).inOrder()
	}

	@Test
	fun `selects a string without its quotes first`() {
		assertThat(steps("val s = \"one t|wo \"")).containsExactly("one two ", "\"one two \"", "val s = \"one two \"").inOrder()
	}

	@Test
	fun `takes the word a caret is behind`() {
		assertThat(steps("val s = foo| + 1").first()).isEqualTo("foo")
		assertThat(steps("val s = f(foo|)").first()).isEqualTo("foo")
		assertThat(steps("val s = foo|").first()).isEqualTo("foo")
	}

	@Test
	fun `selects a declaration before its documentation`() {
		assertThat(steps("package p\n\n/** Doc. */\nfun |f() = 1").take(3))
			.containsExactly("f", "fun f() = 1", "/** Doc. */\nfun f() = 1")
			.inOrder()
	}

	@Test
	fun `keeps a selection it cannot place`() {
		val path = Path.of(createSourceFile("Short.kt", "val a = 1").virtualFile.path)
		val outside = Range(Position(9, 0, 100), Position(9, 5, 105))
		for (selection in listOf(outside, Range.NONE)) {
			assertThat(runBlocking { context(env) { expandSelectionOf(ExpandSelectionParams(path, selection)) } }).isEqualTo(selection)
		}
	}
}
