package dev.mutwakil.androidide.lsp.kotlin.completion

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.InsertTextFormat
import org.jetbrains.kotlin.psi.KtFile
import org.junit.Test
import java.nio.file.Path

/**
 * Exercises named-argument completion against real Kotlin Analysis API resolution.
 *
 * The caret marker is replaced with the same kind of identifier placeholder used by the completion
 * request. This keeps the PSI incomplete at the cursor while allowing the fixture to resolve the
 * surrounding call in its normal analysis environment.
 */
internal class NamedArgumentCandidatesTest : KtLspTest() {

	private fun complete(
		source: String,
		javaSource: String? = null,
	): List<CompletionItem> {
		val caret = source.indexOf(CARET)
		check(caret >= 0) { "Missing caret marker in test source" }
		check(source.indexOf(CARET, caret + CARET.length) < 0) { "Only one caret marker is supported" }

		val partial =
			source
				.substring(0, caret)
				.takeLastWhile { Character.isJavaIdentifierPart(it) }
		val sourceWithoutCaret = source.removeRange(caret, caret + CARET.length)
		val completionSource =
			sourceWithoutCaret.substring(0, caret) +
				PLACEHOLDER +
				sourceWithoutCaret.substring(caret)

		if (javaSource != null) {
			env.createFile("src", "JavaApi.java", javaSource)
		}

		val file = createSourceFile("NamedArgumentCandidates.kt", completionSource)
		val path = env.sourceRoots.first().resolve("NamedArgumentCandidates.kt")

		return collect(file, path, caret, partial)
	}

	private fun collect(
		file: KtFile,
		path: Path,
		offset: Int,
		partial: String,
	): List<CompletionItem> =
		analyzeMaybeDanglingForTest(file) {
			val ctx =
				resolveAnalysisContext(
					env = env,
					file = path,
					ktFile = file,
					offset = offset,
					partial = partial,
				) ?: error("Could not resolve completion context at offset $offset")

			val items = mutableListOf<CompletionItem>()
			context(ctx) {
				collectNamedArgumentCompletions(offset, items)
			}
			items
		}

	private fun List<CompletionItem>.labels(): List<String> = map { it.ideLabel }

	@Test
	fun `offers every unsupplied parameter for a Kotlin function call`() {
		val items =
			complete(
				"""
				package p
				fun target(first: Int, second: String, enabled: Boolean) {}
				fun use() { target(se<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("first =", "second =", "enabled =").inOrder()
	}

	@Test
	fun `does not offer a parameter already supplied positionally`() {
		val items =
			complete(
				"""
				package p
				fun target(first: Int, second: String) {}
				fun use() { target(1, se<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("second =")
	}

	@Test
	fun `does not offer a parameter already supplied by name`() {
		val items =
			complete(
				"""
				package p
				fun target(first: Int, second: String) {}
				fun use() { target(first = 1, se<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("second =")
	}

	@Test
	fun `does not offer the parameter bound by a trailing lambda`() {
		val items =
			complete(
				"""
				package p
				fun target(value: Int = 0, block: () -> Unit) {}
				fun use() { target(bl<caret>) {} }
				""".trimIndent(),
			)

		assertThat(items.labels()).doesNotContain("block =")
	}

	@Test
	fun `does not offer candidates while completing a member selector inside an argument`() {
		val items =
			complete(
				"""
				package p
				class Box { val value = 1 }
				fun target(value: Int) {}
				fun use(box: Box) { target(box.va<caret>) }
				""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}

	@Test
	fun `does not offer candidates while completing the value of a named argument`() {
		val items =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun use() { target(value = va<caret>) }
				""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}

	@Test
	fun `completes an existing argument name without adding another equals sign`() {
		val items =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun use() { target(va<caret> = 1) }
				""".trimIndent(),
			)

		val item = items.single()
		assertThat(item.ideLabel).isEqualTo("value")
		assertThat(item.insertText).isEqualTo("value")
	}

	@Test
	fun `escapes keyword parameter names in snippet text`() {
		val items =
			complete(
				"""
				package p
				fun target(`when`: Int) {}
				fun use() { target(wh<caret>) }
				""".trimIndent(),
			)

		val item = items.single()
		assertThat(item.ideLabel).isEqualTo("when =")
		assertThat(item.insertText).isEqualTo("\\`when\\` = \$0")
		assertThat(item.insertTextFormat).isEqualTo(InsertTextFormat.SNIPPET)
		assertThat(item.snippetDescription).isNotNull()
	}

	@Test
	fun `escapes dollar signs in parameter names for snippets`() {
		val item =
			complete(
				"""
				package p
				fun target(`foo$1`: Int) {}
				fun use() { target(foo<caret>) }
				""".trimIndent(),
			).single()

		assertThat(item.ideLabel).isEqualTo("foo$1 =")
		assertThat(item.insertText).isEqualTo("\\`foo\\$1\\` = $0")
	}

	@Test
	fun `completes a backtick-quoted parameter name`() {
		val item =
			complete(
				"""
				package p
				fun target(`when`: Int) {}
				fun use() { target(`wh<caret>en` = 1) }
				""".trimIndent(),
			).single()

		assertThat(item.ideLabel).isEqualTo("when")
		assertThat(item.insertText).isEqualTo("\\`when\\`")
	}
	@Test
	fun `uses snippet metadata for ordinary named argument candidates`() {
		val item =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun use() { target(va<caret>) }
				""".trimIndent(),
			).single()

		assertThat(item.insertText).isEqualTo("value = \$0")
		assertThat(item.insertTextFormat).isEqualTo(InsertTextFormat.SNIPPET)
		assertThat(item.snippetDescription).isNotNull()
	}

	@Test
	fun `does not offer named arguments for Java methods`() {
		val items =
			complete(
				"""
				package p
				fun use() { JavaApi.target(va<caret>) }
				""".trimIndent(),
				javaSource =
					"""
					package p;
					public class JavaApi {
					    public static void target(int value) {}
					}
					""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}

	@Test
	fun `does not offer named arguments for function type invoke calls`() {
		val items =
			complete(
				"""
				package p
				val callback: (value: Int) -> Unit = {}
				fun use() { callback(va<caret>) }
				""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}

	@Test
	fun `keeps named argument completion for a source declared operator invoke`() {
		val items =
			complete(
				"""
				package p
				class Callback {
				    operator fun invoke(value: Int) {}
				}
				fun use(callback: Callback) { callback(va<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("value =")
	}

	@Test
	fun `does not offer duplicate parameter names from overloads more than once`() {
		val items =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun target(value: String) {}
				fun use() { target(va<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("value =")
	}

	@Test
	fun `offers parameters from each viable overload`() {
		val items =
			complete(
				"""
				package p
				fun target(alpha: Int) {}
				fun target(beta: String) {}
				fun use() { target(<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsAtLeast("alpha =", "beta =")
	}

	@Test
	fun \`does not offer a parameter after a following positional argument\`() {
		val items =
			complete(
				"""
				package p
				fun target(first: Int = 0, second: Int = 0, third: Int = 0) {}
				fun use() { target(th<caret>, 1) }
				""".trimIndent(),
			)

		assertThat(items.labels()).doesNotContain("third =")
	}

	@Test
	fun \`keeps named completion available when no positional argument follows\`() {
		val items =
			complete(
				"""
				package p
				fun target(first: Int = 0, second: Int = 0, third: Int = 0) {}
				fun use() { target(1, 2, th<caret>) }
				""".trimIndent(),
			)

		assertThat(items.labels()).containsExactly("third =")
	}

	@Test
	fun \`does not offer named completion after a spread operator\`() {
		val items =
			complete(
				"""
				package p
				fun target(vararg values: Int) {}
				fun use() { target(*val<caret>) }
				""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}

	@Test
	fun \`sets the IDE sort key for named argument candidates\`() {
		val item =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun use() { target(va<caret>) }
				""".trimIndent(),
			).single()

		assertThat(item.ideSortText).isEqualTo("0value")
	}

	@Test
	fun `returns no candidates outside a call argument`() {
		val items =
			complete(
				"""
				package p
				fun target(value: Int) {}
				fun use() { val local = va<caret> }
				""".trimIndent(),
			)

		assertThat(items).isEmpty()
	}


	@Test
	fun `does not pair backticks across separate call arguments`() {
		val source = "target(`first` = 1, va, `third` = 3)"
		val caret = source.indexOf("va") + 2

		assertThat(findQuotedIdentifierRange(source, caret)).isNull()
	}

	@Test
	fun \`ignores unmatched backticks on preceding lines\`() {
		val source = "val `unfinished\nfun use() { target(`when` = 1) }"
		val caret = source.indexOf("when") + 2
		val expectedStart = source.lastIndexOf('`', caret)

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(expectedStart..source.indexOf('`', expectedStart + 1))
	}

	@Test
	fun \`handles a content quote before a raw string closing delimiter\`() {
		val source = "val marker = " + "\"\"\"" + "x" + "\"\"\"\"" + "\nfun use() { target(`when` = 1) }"
		val caret = source.indexOf("when") + 2

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.lastIndexOf('`', caret)..source.indexOf('`', caret))
	}

	@Test
	fun \`ignores backticks in multi dollar raw string content\`() {
		val source =
			"val marker = " + "$" + "$" + "\"\"\"" + "\${" + "`" + "\"\"\"" +
				"\nfun use() { target(`when` = 1) }"
		val caret = source.indexOf("when") + 2

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.lastIndexOf('`', caret)..source.indexOf('`', caret))
	}

	@Test
	fun `finds quoted identifier when caret is immediately after opening backtick`() {
		val source = "target(`when` = 1)"
		val caret = source.indexOf('`') + 1

		assertThat(findQuotedIdentifierRange(source, caret)).isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `finds quoted identifier containing spaces`() {
		val source = "target(`first name` = 1)"
		val caret = source.indexOf("first") + "first ".length

		assertThat(findQuotedIdentifierRange(source, caret)).isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `finds quoted identifiers containing argument punctuation`() {
		val source = "target(`a=b,c` = 1)"
		val caret = source.indexOf("a=b") + "a=".length

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `ignores backticks inside string literals when finding quoted identifiers`() {
		val source = "target(text = \"`\", va = 2, `third` = 3)"
		val caret = source.indexOf("va") + 2

		assertThat(findQuotedIdentifierRange(source, caret)).isNull()
	}

	@Test
	fun `finds quoted identifier after a block comment opened on a preceding line`() {
		val source = "fun use() {\n    /*\n    \" */ target(`when` = 1)\n}"
		val caret = source.indexOf("when") + 2

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `finds quoted identifiers inside regular string template expressions`() {
		val source = "val text = \"\${target(`when` = 1)}\""
		val caret = source.indexOf("when") + 2

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `finds quoted identifiers inside raw string template expressions`() {
		val source = "val text = " + "\"\"\"" + "\${target(`when` = 1)}" + "\"\"\""
		val caret = source.indexOf("when") + 2

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `does not treat quotes inside quoted identifiers as literal delimiters`() {
		val doubleQuoted = "target(`a\"b` = 1)"
		val doubleQuoteCaret = doubleQuoted.indexOf("a\"b") + 2
		assertThat(findQuotedIdentifierRange(doubleQuoted, doubleQuoteCaret))
			.isEqualTo(doubleQuoted.indexOf('`')..doubleQuoted.lastIndexOf('`'))

		val apostropheQuoted = "target(`a'b` = 1)"
		val apostropheCaret = apostropheQuoted.indexOf("a'b") + 2
		assertThat(findQuotedIdentifierRange(apostropheQuoted, apostropheCaret))
			.isEqualTo(apostropheQuoted.indexOf('`')..apostropheQuoted.lastIndexOf('`'))
	}

	@Test
	fun `finds quoted identifier when caret is immediately after closing backtick`() {
		val source = "target(`when` = 1)"
		val caret = source.indexOf("` =") + "`".length

		assertThat(findQuotedIdentifierRange(source, caret))
			.isEqualTo(source.indexOf('`')..source.lastIndexOf('`'))
	}

	@Test
	fun `preserves other arguments when completing an unquoted argument between quoted names`() {
		val source = "target(`first` = 1, va, `third` = 3)"
		val argumentStart = source.indexOf("va")
		val caret = argumentStart + 2
		val range = findQuotedIdentifierRange(source, caret)
		val edited = buildString {
			append(source, 0, argumentStart)
			append("value = ")
			append(source, caret, source.length)
		}

		assertThat(range).isNull()
		assertThat(edited).isEqualTo("target(`first` = 1, value = , `third` = 3)")
	}

	private companion object {
		const val CARET = "<caret>"
		const val PLACEHOLDER = "NAMED_ARGUMENT_COMPLETION"
	}
}
