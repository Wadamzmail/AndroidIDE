package dev.mutwakil.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ColoredPartsTest {
	/** The parts of [text] with a color of their own, each as its text and its color. */
	private fun parts(
		text: String,
		escape: Int = 0,
		docTag: Int = 0,
		docTagValue: Int = 0,
	) = TreeSitterSpanFactory.coloredParts(text, escape, docTag, docTagValue).map { (range, color) -> text.substring(range) to color }

	private fun string(text: String) = parts(text, escape = 2)

	private fun doc(text: String) = parts(text, docTag = 3, docTagValue = 4)

	@Test
	fun `text without escapes has no parts`() {
		assertThat(string("hello")).isEmpty()
		assertThat(string("")).isEmpty()
	}

	@Test
	fun `escapes are parts of their own`() {
		assertThat(string("""a\tb\n""")).containsExactly("""\t""" to 2, """\n""" to 2).inOrder()
	}

	@Test
	fun `a unicode escape has four digits`() {
		assertThat(string("""\u00e9e""")).containsExactly("""\u00e9""" to 2)
	}

	@Test
	fun `an escaped backslash does not escape what follows`() {
		assertThat(string("""\\n""")).containsExactly("""\\""" to 2)
	}

	@Test
	fun `a backslash at the end is plain`() {
		assertThat(string("a\\")).isEmpty()
	}

	@Test
	fun `a style without colors for parts has none`() {
		assertThat(parts("""a\tb""")).isEmpty()
		assertThat(string(" * @param name")).isEmpty()
	}

	@Test
	fun `a tag that takes a name has it colored`() {
		assertThat(doc(" * @param name the name")).containsExactly("@param" to 3, "name" to 4).inOrder()
		assertThat(doc(" * @param <T> the type")).containsExactly("@param" to 3, "<T>" to 4).inOrder()
		assertThat(doc(" * @param <${'$'}T> the type")).containsExactly("@param" to 3, "<${'$'}T>" to 4).inOrder()
		assertThat(doc("/** @see Foo#bar(int) */")).containsExactly("@see" to 3, "Foo#bar" to 4).inOrder()
	}

	@Test
	fun `a tag that takes no name leaves the text after it`() {
		assertThat(doc(" * @return the name")).containsExactly("@return" to 3)
		assertThat(doc(" * @see <a href=\"x\">x</a>")).containsExactly("@see" to 3)
	}

	@Test
	fun `inline tags are colored anywhere`() {
		assertThat(doc(" * Uses {@link Foo} and {@code x}."))
			.containsExactly("@link" to 3, "Foo" to 4, "@code" to 3)
			.inOrder()
	}

	@Test
	fun `an at sign inside the text is not a tag`() {
		assertThat(doc(" * Mail me@example.com or @someone")).isEmpty()
	}

	@Test
	fun `a tag without a color for names leaves them`() {
		assertThat(parts(" * @param name", docTag = 3)).containsExactly("@param" to 3)
	}

	@Test
	fun `names have their color without one for tags`() {
		assertThat(parts(" * @param name", docTagValue = 4)).containsExactly("name" to 4)
	}
}
