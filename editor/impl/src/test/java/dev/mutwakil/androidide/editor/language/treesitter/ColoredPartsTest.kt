package dev.mutwakil.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.editor.schemes.StyleDef
import org.junit.Test

class ColoredPartsTest {
	private val string = StyleDef(fg = 1, escape = 2)
	private val doc = StyleDef(fg = 1, docTag = 3, docTagValue = 4)

	/** The parts of [text] with a color of their own, each as its text and its color. */
	private fun parts(
		style: StyleDef,
		text: String,
	) = TreeSitterSpanFactory.coloredParts(style, text).map { (range, color) -> text.substring(range) to color }

	@Test
	fun `text without escapes has no parts`() {
		assertThat(parts(string, "hello")).isEmpty()
		assertThat(parts(string, "")).isEmpty()
	}

	@Test
	fun `escapes are parts of their own`() {
		assertThat(parts(string, """a\tb\n""")).containsExactly("""\t""" to 2, """\n""" to 2).inOrder()
	}

	@Test
	fun `a unicode escape has four digits`() {
		assertThat(parts(string, """\u00e9e""")).containsExactly("""\u00e9""" to 2)
	}

	@Test
	fun `an escaped backslash does not escape what follows`() {
		assertThat(parts(string, """\\n""")).containsExactly("""\\""" to 2)
	}

	@Test
	fun `a backslash at the end is plain`() {
		assertThat(parts(string, "a\\")).isEmpty()
	}

	@Test
	fun `a style without colors for parts has none`() {
		assertThat(parts(StyleDef(fg = 1), """a\tb""")).isEmpty()
		assertThat(parts(string, " * @param name")).isEmpty()
	}

	@Test
	fun `a tag that takes a name has it colored`() {
		assertThat(parts(doc, " * @param name the name")).containsExactly("@param" to 3, "name" to 4).inOrder()
		assertThat(parts(doc, " * @param <T> the type")).containsExactly("@param" to 3, "<T>" to 4).inOrder()
		assertThat(parts(doc, " * @param <${'$'}T> the type")).containsExactly("@param" to 3, "<${'$'}T>" to 4).inOrder()
		assertThat(parts(doc, "/** @see Foo#bar(int) */")).containsExactly("@see" to 3, "Foo#bar" to 4).inOrder()
	}

	@Test
	fun `a tag that takes no name leaves the text after it`() {
		assertThat(parts(doc, " * @return the name")).containsExactly("@return" to 3)
		assertThat(parts(doc, " * @see <a href=\"x\">x</a>")).containsExactly("@see" to 3)
	}

	@Test
	fun `inline tags are colored anywhere`() {
		assertThat(parts(doc, " * Uses {@link Foo} and {@code x}."))
			.containsExactly("@link" to 3, "Foo" to 4, "@code" to 3)
			.inOrder()
	}

	@Test
	fun `an at sign inside the text is not a tag`() {
		assertThat(parts(doc, " * Mail me@example.com or @someone")).isEmpty()
	}

	@Test
	fun `a tag without a color for names leaves them`() {
		assertThat(parts(StyleDef(fg = 1, docTag = 3), " * @param name")).containsExactly("@param" to 3)
	}

	@Test
	fun `names have their color without one for tags`() {
		assertThat(parts(StyleDef(fg = 1, docTagValue = 4), " * @param name")).containsExactly("name" to 4)
	}
}
