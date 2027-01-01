package dev.mutwakil.androidide.lsp.models

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.lang.reflect.Modifier

class DocCommentsTest {
	private fun javadoc(text: String) = DocComments.parseJavadoc(text)

	private fun kdoc(text: String) = DocComments.parseKDoc(text)

	private fun Documentation.entriesOf(kind: SectionKind) = sections.firstOrNull { it.kind == kind }?.entries.orEmpty()

	@Test
	fun `a Javadoc comment loses its asterisks and keeps its paragraphs`() {
		val doc =
			javadoc(
				"""
				/**
				 * Adds a listener,
				 * at once.
				 *
				 * <p>Not <b>thread</b> <i>safe</i>.</p>
				 */
				""".trimIndent(),
			)

		assertThat(doc.description).isEqualTo("Adds a listener, at once.\n\nNot **thread** *safe*.")
	}

	@Test
	fun `Javadoc inline tags become code`() {
		val doc = javadoc("Like {@code List<String>}, {@link Map#get(Object, int)}, {@link #close() it} and {@linkplain Foo the foo}.")

		assertThat(doc.description).isEqualTo("Like `List<String>`, `Map.get(Object, int)`, `it` and the foo.")
	}

	@Test
	fun `a preformatted block stays as written`() {
		val doc = javadoc("Use:\n<pre>{@code\nif (a < b) {\n    run();\n}\n}</pre>\nDone.")

		assertThat(doc.description).isEqualTo("Use:\n\n```\n\nif (a < b) {\n    run();\n}\n```\n\nDone.")
	}

	@Test
	fun `lists, entities and characters that mean something in Markdown`() {
		val doc = javadoc("Of a_b * 2 &lt; 5:<ul><li>One</li><li>Two<ol><li>Deep</li></ol></li></ul>End")

		assertThat(doc.description).isEqualTo("Of a\\_b \\* 2 \\< 5:\n\n- One\n- Two\n    1. Deep\n\nEnd")
	}

	@Test
	fun `Javadoc block tags become sections in a fixed order`() {
		val doc =
			javadoc(
				"""
				/**
				 * Reads.
				 * @see java.io.Reader#read()
				 * @return the {@code int}
				 * @param <T> the type
				 * @param size how
				 *             many
				 * @throws IOException if it fails
				 * @hide
				 */
				""".trimIndent(),
			)

		assertThat(doc.description).isEqualTo("Reads.")
		assertThat(doc.sections.map { it.kind })
			.containsExactly(SectionKind.PARAMETERS, SectionKind.RETURNS, SectionKind.THROWS, SectionKind.SEE_ALSO)
			.inOrder()
		assertThat(doc.entriesOf(SectionKind.PARAMETERS)).containsExactly("`<T>` – the type", "`size` – how many").inOrder()
		assertThat(doc.entriesOf(SectionKind.THROWS)).containsExactly("`IOException` – if it fails")
		assertThat(doc.entriesOf(SectionKind.SEE_ALSO)).containsExactly("`java.io.Reader.read()`")
	}

	@Test
	fun `KDoc stays Markdown and its links to declarations become code`() {
		val doc =
			kdoc(
				"""
				/**
				 * Shows [text] with [the style][Style.Bold], see [docs](https://a.b) and `[raw]`.
				 *
				 * ```kotlin
				 * @Composable
				 * fun a(x: Array<Int>) = x[index]
				 * ```
				 * @param text what to show
				 * @property size its [size]
				 * @receiver the scope
				 */
				""".trimIndent(),
			)

		assertThat(doc.description).isEqualTo(
			"Shows `text` with `the style`, see [docs](https://a.b) and `[raw]`.\n\n" +
				"```kotlin\n@Composable\nfun a(x: Array<Int>) = x[index]\n```",
		)
		assertThat(doc.entriesOf(SectionKind.PARAMETERS)).containsExactly("`text` – what to show")
		assertThat(doc.entriesOf(SectionKind.PROPERTIES)).containsExactly("`size` – its `size`")
		assertThat(doc.entriesOf(SectionKind.RECEIVER)).containsExactly("the scope")
	}

	@Test
	fun `a one line comment`() {
		assertThat(kdoc("/** The name. */").description).isEqualTo("The name.")
		assertThat(javadoc("/** @return the name */").entriesOf(SectionKind.RETURNS)).containsExactly("the name")
	}

	@Test
	fun `what a comment says about one member`() {
		val comment = "/**\n * A user.\n * @property name its [Name]\n * @param age years\n */"

		assertThat(DocComments.describeMember(comment, "name", isKDoc = true)).isEqualTo("its `Name`")
		assertThat(DocComments.describeMember(comment, "age", isKDoc = true)).isEqualTo("years")
		assertThat(DocComments.describeMember(comment, "size", isKDoc = true)).isNull()
	}

	@Test
	fun `a line that looks like a tag is text inside code`() {
		val inline = javadoc("Example: {@code\n@Deprecated\nvoid f() {}\n}\n@return result")
		assertThat(inline.description).isEqualTo("Example: `@Deprecated void f() {}`")
		assertThat(inline.entriesOf(SectionKind.RETURNS)).containsExactly("result")

		val pre = javadoc("<PRE class=\"x\">\n@Deprecated\n</PRE>\n@return result")
		assertThat(pre.description).contains("@Deprecated")
		assertThat(pre.entriesOf(SectionKind.RETURNS)).containsExactly("result")

		// An element of another name, and tags that are never closed, hide nothing.
		for (text in listOf("The {@code <prefix>} token.", "A <pre> block", "A {@code <pre>} block", "Like {@code this")) {
			assertThat(javadoc("$text\n@return result").entriesOf(SectionKind.RETURNS)).containsExactly("result")
		}
	}

	@Test
	fun `a fence is closed by one of its own kind`() {
		val nested = "````\n```\n@param no [x]\n````"
		val doc = kdoc("$nested\n@param yes this")
		assertThat(doc.description).isEqualTo(nested)
		assertThat(doc.entriesOf(SectionKind.PARAMETERS)).containsExactly("`yes` – this")

		val tildes = "~~~\n@param no [x]\n```\n~~~"
		assertThat(kdoc("$tildes\n@param yes this").description).isEqualTo(tildes)
	}

	@Test
	fun `indented code in KDoc stays as written`() {
		val doc = kdoc("/**\n * Example:\n *\n *     val n = a[index]\n *     @Volatile var x\n *\n * See [index].\n * @return n\n */")

		assertThat(doc.description).isEqualTo("Example:\n\n    val n = a[index]\n    @Volatile var x\n\nSee `index`.")
		assertThat(doc.entriesOf(SectionKind.RETURNS)).containsExactly("n")
		assertThat(kdoc("- One\n\n    More of [it]").description).isEqualTo("- One\n\n    More of `it`")
		assertThat(kdoc("/**\n     Runs.\n\n     @return n\n     */").entriesOf(SectionKind.RETURNS)).containsExactly("n")
	}

	@Test
	fun `indented code in a list item of KDoc stays as written`() {
		val doc = kdoc("/**\n * - Of [it],\n *\n *         val n = a[index]\n *         @Volatile var x\n *\n *   More of [it]\n *     - Of [it]\n * @return n\n */")

		assertThat(doc.description)
			.isEqualTo("- Of `it`,\n\n        val n = a[index]\n        @Volatile var x\n\n  More of `it`\n    - Of `it`")
		assertThat(doc.entriesOf(SectionKind.RETURNS)).containsExactly("n")
		assertThat(kdoc("- One\n  - Two\n\n- Three\n\nText\n\n    a[i]").description).endsWith("    a[i]")
	}

	@Test
	fun `inline code with several backticks is not searched for links`() {
		assertThat(kdoc("``arr[index]`` and `b[i]` of [arr]").description).isEqualTo("``arr[index]`` and `b[i]` of `arr`")
	}

	@Test
	fun `code keeps its blank lines, backticks and entities`() {
		assertThat(javadoc("<pre>first\n\n\nlast</pre>").description).isEqualTo("```\nfirst\n\n\nlast\n```")
		assertThat(javadoc("<pre>a\n```\nb</pre>").description).isEqualTo("````\na\n```\nb\n````")
		assertThat(javadoc("{@code `id`}").description).isEqualTo("`` `id` ``")
		assertThat(javadoc("{@code &lt;tag&gt;} and <code>&lt;tag&gt;</code>").description).isEqualTo("`&lt;tag&gt;` and `<tag>`")
	}

	@Test
	fun `paragraphs and breaks make no more than one blank line`() {
		assertThat(javadoc("a<p>\n<p>b<br><br><br>c<ul><li><p>d</p></li></ul>").description).isEqualTo("a\n\nb  \n  \nc\n\n- d")
	}

	@Test
	fun `preformatted text without asterisks keeps its indentation`() {
		val doc = javadoc("/** <pre>\n    first\n      last\n    </pre> */")

		assertThat(doc.description).isEqualTo("```\n\n    first\n      last\n```")
	}

	@Test(timeout = 5_000)
	fun `broken markup of any length is read in one pass`() {
		for (markup in listOf("{@code ", "{@x ", "{@linkplain a ", "{", "<pre>", "<br>", "<ul><li>", "<code>")) {
			javadoc(markup.repeat(100_000))
		}
		javadoc("Intro.\n" + "\n".repeat(100_000) + "End.")
		javadoc("{@x ".repeat(50_000) + "}".repeat(50_000))
	}

	@Test
	fun `a comment that only inherits`() {
		assertThat(DocComments.isInheritOnly("/** {@inheritDoc} */")).isTrue()
		assertThat(DocComments.isInheritOnly("/**\n * {@inheritDoc}\n * More.\n */")).isFalse()
	}

	@Test
	fun `broken markup leaves its text and ends`() {
		assertThat(javadoc("a < b && c {@code open").description).isEqualTo("a \\< b && c `open`")
		assertThat(javadoc("<pre>x").description).isEqualTo("```\nx\n```")
		assertThat(javadoc("").isEmpty).isTrue()
	}

	@Test
	fun `no pattern has a brace that Android's regex engine rejects`() {
		val classes = generateSequence(listOf<Class<*>>(DocComments::class.java)) { it.flatMap { c -> c.declaredClasses.asList() }.ifEmpty { null } }.flatten()
		val files = listOf("DocCommentsKt", "MarkdownCodeKt").mapNotNull { runCatching { Class.forName("dev.mutwakil.androidide.lsp.models.$it") }.getOrNull() }
		val patterns =
			(classes + files)
				.flatMap { type -> type.declaredFields.filter { it.type == Regex::class.java && Modifier.isStatic(it.modifiers) } }
				.map { field ->
					field.isAccessible = true
					(field.get(null) as Regex).pattern
				}.toList()

		assertThat(patterns.size).isAtLeast(8)
		for (pattern in patterns) {
			val rest = pattern.replace(Regex("""\\."""), "").replace(Regex("""\[[^\]]*\]"""), "").replace(Regex("""\{\d+(,\d*)?\}"""), "")
			assertWithMessage(pattern).that(rest).doesNotContainMatch("[{}]")
		}
	}
}
