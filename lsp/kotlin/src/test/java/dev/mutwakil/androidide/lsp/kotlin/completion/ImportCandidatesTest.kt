package dev.mutwakil.androidide.lsp.kotlin.completion

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.indexing.jvm.JvmFunctionInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import org.junit.Test

/** Tests import-path PSI extraction and the completion item produced for an import candidate. */
internal class ImportCandidatesTest : KtLspTest() {
	@Test
	fun `extracts qualified import segments from PSI`() {
		val source =
			"""
			package sample
			import org.example.ba${KT_COMPLETION_PLACEHOLDER}.nested
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)

		val segments =
			file.importDirectives
				.single()
				.importedReference!!
				.importPathSegments()

		assertThat(segments).containsExactly("org", "example", "ba${KT_COMPLETION_PLACEHOLDER}", "nested").inOrder()
	}

	@Test
	fun `extracts incomplete import path without flattening PSI text`() {
		val source =
			"""
			package sample
			import org.example.ba${KT_COMPLETION_PLACEHOLDER}
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)

		val segments =
			file.importDirectives
				.single()
				.importedReference!!
				.importPathSegments()

		assertThat(segments).containsExactly("org", "example", "ba${KT_COMPLETION_PLACEHOLDER}").inOrder()
	}

	@Test
	fun `uses only the qualifier before the placeholder segment`() {
		val segments = listOf("org", "example", "ba${KT_COMPLETION_PLACEHOLDER}", "nested")

		assertThat(segments.importPathAtPlaceholder())
			.isEqualTo(
				ImportPathAtCaret(
					parentPath = "org.example",
					currentSegment = "ba${KT_COMPLETION_PLACEHOLDER}",
				),
			)
	}

	@Test
	fun `returns no import path when PSI has no completion placeholder`() {
		assertThat(listOf("org", "example", "nested").importPathAtPlaceholder()).isNull()
	}

	@Test
	fun `extracts the prefix from a quoted PSI import segment`() {
		val source =
			"""
			package sample
			import org.example.`foo-ba${KT_COMPLETION_PLACEHOLDER}r`
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)
		val segments =
			file.importDirectives
				.single()
				.importedReference!!
				.importPathSegments()

		assertThat(segments.importPathAtPlaceholder()!!.importPrefixAtCaret()).isEqualTo("foo-ba")
	}

	@Test
	fun `uses the PSI segment prefix before the caret including quoted punctuation`() {
		assertThat(
			ImportPathAtCaret("org.example", "foo-ba${KT_COMPLETION_PLACEHOLDER}r").importPrefixAtCaret(),
		).isEqualTo("foo-ba")
		assertThat(
			ImportPathAtCaret("org.example", "`foo-ba${KT_COMPLETION_PLACEHOLDER}r").importPrefixAtCaret(),
		).isEqualTo("foo-ba")
	}

	@Test
	fun `replacement range includes existing backticks around the segment`() {
		val line = "import p.`fo-o`"
		val column = "import p.`fo".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo(line.length)
	}

	@Test
	fun `replacement range includes whitespace inside a backtick identifier`() {
		val line = "import p.`foo bar`"
		val column = "import p.`foo ba".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo(line.length)
	}

	@Test
	fun `replacement range treats dots inside backticks as identifier content`() {
		val line = "import p.`foo.bar`"
		val column = "import p.`foo.ba".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo(line.length)
	}

	@Test
	fun `replacement range stops before a trailing line comment`() {
		val line = "import p.foo// keep"
		val column = "import p.fo".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo("import p.foo".length)
	}

	@Test
	fun `ignores backticks inside block comments before the import path`() {
		val line = "import /* ` */ p.foo"
		val column = "import /* ` */ p.fo".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import /* ` */ p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo(line.length)
	}

	@Test
	fun `ignores nested block comments while finding the import segment`() {
		val line = "import /* outer /* ` */ still comment */ p.foo"
		val column = "import /* outer /* ` */ still comment */ p.fo".length

		assertThat(importIdentifierStart(line, column)).isEqualTo("import /* outer /* ` */ still comment */ p.".length)
		assertThat(importIdentifierEnd(line, column)).isEqualTo(line.length)
	}

	@Test
	fun `extends replacement through the current import segment only`() {
		val line = "import java.util.nested"
		val column = "import java.ut".length

		assertThat(importIdentifierEnd(line, column)).isEqualTo("import java.util".length)
	}

	@Test
	fun `extends replacement through the closing backtick but not the next qualifier`() {
		val line = "import p.`foo-ba-r`.Nested"
		val column = "import p.`foo-ba".length

		assertThat(importIdentifierEnd(line, column)).isEqualTo("import p.`foo-ba-r`".length)
	}

	@Test
	fun `indexes import package paths and Java static members`() {
		val symbol =
			JvmSymbol(
				key = "org/example/Owner#member",
				sourceId = "source",
				name = "org.example.Owner.member",
				shortName = "member",
				packageName = "org.example",
				kind = JvmSymbolKind.FUNCTION,
				language = JvmSourceLanguage.JAVA,
				data = JvmFunctionInfo(containingClassName = "org/example/Owner", isStatic = true),
			)

		val fields = JvmSymbolDescriptor.fieldValues(symbol)

		assertThat(fields[JvmSymbolDescriptor.KEY_IMPORT_PACKAGE_PATH]).isEqualTo("org.example")
		assertThat(fields[JvmSymbolDescriptor.KEY_IMPORT_PACKAGE_ROOT]).isEqualTo("org")
		assertThat(fields[JvmSymbolDescriptor.KEY_IMPORT_STATIC_MEMBER]).isEqualTo("true")
		assertThat(
			JvmSymbolDescriptor.fieldValues(
				symbol.copy(data = (symbol.data as JvmFunctionInfo).copy(isStatic = false)),
			)[JvmSymbolDescriptor.KEY_IMPORT_STATIC_MEMBER],
		).isNull()
	}

	@Test
	fun `assigns IDE sort text to package candidates`() {
		val source =
			"""
			package sample
			import org.example.ba${KT_COMPLETION_PLACEHOLDER}
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)
		val path = env.sourceRoots.first().resolve("ImportCandidates.kt")
		val offset = source.indexOf(KT_COMPLETION_PLACEHOLDER)

		val item =
			analyzeMaybeDanglingForTest(file) {
				val ctx =
					resolveAnalysisContext(
						env = env,
						file = path,
						ktFile = file,
						offset = offset,
						partial = "ba",
					) ?: error("Could not resolve import completion context")
				context(ctx) {
					importCandidateToCompletionItem(
						ImportCandidate(name = "subpackage", isPackage = true),
						inImportDirective = true,
					) ?: error("Package candidate did not produce a completion item")
				}
			}

		assertThat(item.ideLabel).isEqualTo("subpackage")
		assertThat(item.ideSortText).isEqualTo("0subpackage")
		assertThat(item.completionKind).isEqualTo(CompletionItemKind.MODULE)
	}

	@Test
	fun `escapes Kotlin keywords in import insertion text`() {
		val source =
			"""
			package sample
			import org.example.ba${KT_COMPLETION_PLACEHOLDER}
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)
		val path = env.sourceRoots.first().resolve("ImportCandidates.kt")
		val offset = source.indexOf(KT_COMPLETION_PLACEHOLDER)

		val item =
			analyzeMaybeDanglingForTest(file) {
				val ctx =
					resolveAnalysisContext(
						env = env,
						file = path,
						ktFile = file,
						offset = offset,
						partial = "wh",
					) ?: error("Could not resolve import completion context")
				context(ctx) {
					importCandidateToCompletionItem(
						ImportCandidate(name = "when", isPackage = true),
						inImportDirective = true,
					) ?: error("Package candidate did not produce a completion item")
				}
			}

		assertThat(item.ideLabel).isEqualTo("when")
		assertThat(item.insertText).isEqualTo("`when`")
	}

	@Test
	fun `preserves backticks for an already quoted import segment`() {
		val source =
			"""
			package sample
			import org.example.`ba${KT_COMPLETION_PLACEHOLDER}`
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)
		val path = env.sourceRoots.first().resolve("ImportCandidates.kt")
		val offset = source.indexOf(KT_COMPLETION_PLACEHOLDER)

		val item =
			analyzeMaybeDanglingForTest(file) {
				val ctx =
					resolveAnalysisContext(
						env = env,
						file = path,
						ktFile = file,
						offset = offset,
						partial = "ba",
					) ?: error("Could not resolve import completion context")
				context(ctx) {
					importCandidateToCompletionItem(
						ImportCandidate(name = "subpackage", isPackage = true, isQuoted = true),
						inImportDirective = true,
					) ?: error("Package candidate did not produce a completion item")
				}
			}

		assertThat(item.ideLabel).isEqualTo("subpackage")
		assertThat(item.insertText).isEqualTo("`subpackage`")
	}

	@Test
	fun `does not create a completion item for a symbol-less declaration candidate`() {
		val source =
			"""
			package sample
			import org.example.ba${KT_COMPLETION_PLACEHOLDER}
			""".trimIndent()
		val file = createSourceFile("ImportCandidates.kt", source)
		val path = env.sourceRoots.first().resolve("ImportCandidates.kt")
		val offset = source.indexOf(KT_COMPLETION_PLACEHOLDER)

		val item =
			analyzeMaybeDanglingForTest(file) {
				val ctx =
					resolveAnalysisContext(
						env = env,
						file = path,
						ktFile = file,
						offset = offset,
						partial = "ba",
					) ?: error("Could not resolve import completion context")
				context(ctx) {
					importCandidateToCompletionItem(ImportCandidate(name = "MissingSymbol"), inImportDirective = true)
				}
			}

		assertThat(item).isNull()
	}
}
