package dev.mutwakil.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SplitEscapesTest {
	/** The parts of [text], with escape sequences in angle brackets. */
	private fun split(text: String) =
		TreeSitterSpanFactory.splitEscapes(text).map { (range, isEscape) ->
			text.substring(range).let { if (isEscape) "<$it>" else it }
		}

	@Test
	fun `text without escapes is one part`() {
		assertThat(split("hello")).containsExactly("hello")
	}

	@Test
	fun `no text has no parts`() {
		assertThat(split("")).isEmpty()
	}

	@Test
	fun `escapes are parts of their own`() {
		assertThat(split("""a\tb\n""")).containsExactly("a", """<\t>""", "b", """<\n>""").inOrder()
	}

	@Test
	fun `a unicode escape has four digits`() {
		assertThat(split("""\u00e9e""")).containsExactly("""<\u00e9>""", "e").inOrder()
	}

	@Test
	fun `an escaped backslash does not escape what follows`() {
		assertThat(split("""\\n""")).containsExactly("""<\\>""", "n").inOrder()
	}

	@Test
	fun `a backslash at the end is plain`() {
		assertThat(split("""a\""")).containsExactly("""a\""")
	}
}
