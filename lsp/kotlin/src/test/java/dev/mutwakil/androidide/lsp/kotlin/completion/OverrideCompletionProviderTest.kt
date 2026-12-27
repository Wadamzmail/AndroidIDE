package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import io.github.rosemoe.sora.lang.completion.snippet.PlaceholderItem
import io.github.rosemoe.sora.lang.completion.snippet.PlainTextItem
import io.github.rosemoe.sora.lang.completion.snippet.parser.CodeSnippetParser
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideCompletionProviderTest : KtLspTest() {
	private var completionFileIndex = 0

	private fun logCompletionItems(
		testName: String,
		items: List<CompletionItem>,
	) {
		println(
			"[OverrideCompletionProviderTest][$testName] count=${items.size} " +
				items.joinToString(separator = " | ") { item ->
					"label=${item.ideLabel}, detail=${item.detail}, " +
						"insertText=${item.insertText?.replace("\\n", "\\\\n")?.replace("\\t", "\\\\t")}, " +
						"imports=${(item.additionalEditHandler as? OverrideCompletionEditHandler)?.imports}"
				},
		)
	}

	@Test
	fun `resolves the current class body element before walking its parents`() {
		val classContent =
			"""
			open class Base {
				open fun load() {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()
		val classFile = createSourceFile("ClassBody.kt", classContent)
		val classContext =
			analyzeMaybeDanglingForTest(classFile) {
				resolveAnalysisContext(
					env,
					env.sourceRoots.first().resolve("ClassBody.kt"),
					classFile,
					classContent.lastIndexOf("loa") + 2,
					"loa",
				)
			}
		assertEquals(DeclarationContext.CLASS_BODY, classContext?.declarationContext)

		val functionContent =
			"""
			open class Base {
				open fun load() {}
			}
			class Child : Base() {
				fun test() {
					loa
				}
			}
			""".trimIndent()
		val functionFile = createSourceFile("FunctionBody.kt", functionContent)
		val functionContext =
			analyzeMaybeDanglingForTest(functionFile) {
				resolveAnalysisContext(
					env,
					env.sourceRoots.first().resolve("FunctionBody.kt"),
					functionFile,
					functionContent.lastIndexOf("loa") + 2,
					"loa",
				)
			}
		assertEquals(DeclarationContext.FUNCTION_BODY, functionContext?.declarationContext)
	}

	private fun complete(
		content: String,
		prefix: String,
	): List<CompletionItem> {
		val fileName = "OverrideCompletion${completionFileIndex++}.kt"
		val ktFile = createSourceFile(fileName, content)
		val offset = content.lastIndexOf(prefix) + prefix.length - 1
		val path = env.sourceRoots.first().resolve(fileName)
		return analyzeMaybeDanglingForTest(ktFile) {
			val analysisContext =
				resolveAnalysisContext(env, path, ktFile, offset, prefix)
					?: return@analyzeMaybeDanglingForTest emptyList()
			val items = mutableListOf<CompletionItem>()
			context(analysisContext) {
				collectOverrideCompletions(items)
			}
			items
		}
	}

	@Test
	fun `offers inherited concrete methods as complete overrides with super calls`() {
		val content =
			"""
			open class Base {
				open fun onCreate(state: String?) {}
			}
			class Child : Base() {
				onC
			}
			""".trimIndent()

		val items = complete(content, "onC")
		logCompletionItems("offers inherited concrete methods", items)
		val item = items.single()
		assertEquals("onCreate", item.ideLabel)
		assertTrue(item.insertText!!.startsWith("override fun onCreate(state: kotlin.String?)"))
		assertTrue(item.insertText!!.contains("super.onCreate(state)"))
		assertTrue(item.snippetDescription != null)
	}

	@Test
	fun `preserves suspend modifier for class-body suggestions`() {
		val content =
			"""
			open class Base {
				open suspend fun load() {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.startsWith("override suspend fun load()"))
	}

	@Test
	fun `uses TODO for abstract inherited methods`() {
		val content =
			"""
			abstract class Base {
				abstract fun required(value: Int): String
			}
			class Child : Base() {
				req
			}
			""".trimIndent()

		val items = complete(content, "req")
		logCompletionItems("uses TODO for abstract methods", items)
		val item = items.single()
		assertTrue(item.insertText!!.contains("override fun required(value: kotlin.Int): kotlin.String"))
		assertTrue(item.insertText!!.contains("TODO(\"Not yet implemented\")"))
		assertTrue(!item.insertText!!.contains("super.required"))
	}

	@Test
	fun `does not offer final or already overridden members`() {
		val content =
			"""
			open class Base {
				open fun available() {}
				fun finalMethod() {}
				open fun alreadyDone() {}
			}
			class Child : Base() {
				override fun alreadyDone() {}
				ava
			}
			""".trimIndent()

		val available = complete(content, "ava")
		assertEquals(listOf("available"), available.map { it.ideLabel })
		val finalContent =
			content.replace(Regex("""(?m)^([ \t]*)ava$""")) { "${it.groupValues[1]}fin" }
		val alreadyOverriddenContent =
			content.replace(Regex("""(?m)^([ \t]*)ava$""")) { "${it.groupValues[1]}alr" }
		assertTrue(complete(finalContent, "fin").none { it.ideLabel == "finalMethod" })
		assertTrue(complete(alreadyOverriddenContent, "alr").none { it.ideLabel == "alreadyDone" })
	}

	@Test
	fun `omits declaration prefix when completing an existing override name`() {
		val content =
			"""
			open class Base {
				open fun onCreate() {}
			}
			class Child : Base() {
				override fun onC
			}
			""".trimIndent()

		val item = complete(content, "onC").single()
		assertTrue(item.insertText!!.startsWith("onCreate()"))
		assertTrue(!item.insertText!!.startsWith("override fun"))
	}

	@Test
	fun `filters candidates by an existing override declaration kind`() {
		val content =
			"""
			open class Base {
				open fun titleText() {}
				open val title: String = "base"
			}
			class Child : Base() {
				override fun tit
			}
			""".trimIndent()

		val items = complete(content, "tit")
		logCompletionItems("filters existing override declaration kind", items)
		assertEquals(listOf("titleText"), items.map { it.ideLabel })
	}

	@Test
	fun `completes an existing var override of an inherited val with a setter`() {
		val content =
			"""
			open class Base {
				open val title: String
					get() = "base"
			}
			class Child : Base() {
				override var tit
			}
			""".trimIndent()

		val items = complete(content, "tit")
		logCompletionItems("existing var override of inherited val", items)
		val item = items.single()
		assertTrue(item.insertText!!.startsWith("title: kotlin.String"))
		assertTrue(item.insertText!!.contains("get() = super.title"))
		assertTrue(item.insertText!!.contains("set(value) { TODO(\"Not yet implemented\") }"))
	}

	@Test
	fun `escapes inherited keyword identifiers in declarations and super calls`() {
		val content =
			"""
			open class Base {
				open fun `in`(`when`: String) {}
			}
			class Child : Base() {
				in
			}
			""".trimIndent()

		val items = complete(content, "in")
		logCompletionItems("escaped keyword identifiers", items)
		val item = items.single()
		val parsed = CodeSnippetParser.parse(item.insertText!!)
		val parsedText = parsed.items!!.filterIsInstance<PlainTextItem>().joinToString("") { it.text }
		assertTrue(parsedText.startsWith("override fun `in`(`when`: kotlin.String)"))
		assertTrue(parsedText.contains("super.`in`(`when`)"))
		assertTrue(parsed.items!!.any { it is PlaceholderItem && it.definition.id == 0 })
	}

	@Test
	fun does_not_offer_overrides_in_nested_class_constructor_defaults() {
		val content =
			"""
			open class Base {
				open fun title() = ""
			}
			fun title() = ""
			class Outer {
				class Child(val text: String = tit) : Base()
			}
			""".trimIndent()

		assertTrue(complete(content, "tit").none { it.ideLabel == "title" })
	}

	@Test
	fun allows_existing_operator_override_without_repeating_operator() {
		val content =
			"""
			open class Base {
				open operator fun get(index: Int): String = ""
			}
			class Child : Base() {
				override fun ge
			}
			""".trimIndent()

		assertEquals("get", complete(content, "ge").single().ideLabel)
	}

	@Test
	fun names_arguments_following_a_vararg_in_concrete_super_calls() {
		val content =
			"""
			open class Base {
				open fun send(vararg items: String, end: String) {}
			}
			class Child : Base() {
				sen
			}
			""".trimIndent()

		val items = complete(content, "sen")
		logCompletionItems("vararg super call arguments", items)
		val item = items.single()
		assertTrue(item.insertText!!.contains("super.send(*items, end = end)"))
	}

	@Test
	fun does_not_shorten_super_receivers_that_start_with_uppercase_names() {
		val content =
			"""
			open class Base {
				open fun Build() {}
			}
			class Child : Base() {
				Bui
			}
			""".trimIndent()

		val items = complete(content, "Bui")
		logCompletionItems("uppercase super receiver", items)
		val item = items.single()
		assertTrue(item.insertText!!.contains("super.Build()"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun keeps_default_imported_signature_types_qualified_when_same_package_can_shadow_them() {
		createSourceFile("String.kt", "package app\nclass String")
		val content =
			"""
			package app
			open class Base {
				open fun load(value: kotlin.String) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("value: kotlin.String"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun keeps_function_type_parameter_names_from_shadowing_signature_types() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		val content =
			"""
			package app
			open class Base {
				open fun <Payload> load(value: types.Payload) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("<Payload> load(value: types.Payload)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun escapes_punctuation_in_inherited_identifiers_for_snippets() {
		val quoted = 96.toChar()
		val content = "open class Base { open fun ${quoted}cash-name$quoted() {} }\nclass Child : Base() {\n cas\n}"

		val item = complete(content, "cas").single()
		val parsed = CodeSnippetParser.parse(item.insertText!!)
		val parsedText = parsed.items!!.filterIsInstance<PlainTextItem>().joinToString("") { it.text }
		assertTrue(parsedText.contains(quoted + "cash-name" + quoted))
		assertTrue(parsed.items!!.any { it is PlaceholderItem && it.definition.id == 0 })
	}

	@Test
	fun `does not offer overrides inside function bodies`() {
		val content =
			"""
			open class Base {
				open fun onCreate() {}
			}
			class Child : Base() {
				fun test() {
					onC
				}
			}
			""".trimIndent()

		assertTrue(complete(content, "onC").isEmpty())
	}

	@Test
	fun `generates property overrides with inherited accessors`() {
		val content =
			"""
			open class Base {
				open val title: String
					get() = "base"
				open var count: Int = 0
			}
			class Child : Base() {
				tit
			}
			""".trimIndent()

		val titleItems = complete(content, "tit")
		logCompletionItems("inherited property accessors", titleItems)
		val title = titleItems.single()
		assertTrue(title.insertText!!.contains("override val title: kotlin.String"))
		assertTrue(title.insertText!!.contains("get() = super.title"))
		val parsedTitle = CodeSnippetParser.parse(title.insertText!!)
		val parsedTitleText = parsedTitle.items!!.filterIsInstance<PlainTextItem>().joinToString("") { it.text }
		assertTrue(parsedTitleText.contains("get() = super.title"))
		assertTrue(parsedTitle.items!!.any { it is PlaceholderItem && it.definition.id == 0 })

		val countContent =
			"""
			open class Base {
				open var count: Int = 0
			}
			class Child : Base() {
				cou
			}
			""".trimIndent()
		val count = complete(countContent, "cou").single()
		assertTrue(count.insertText!!.contains("override var count: kotlin.Int"))
		assertTrue(count.insertText!!.contains("get() = super.count"))
		assertTrue(count.insertText!!.contains("set(value) { super.count = value }"))
	}

	@Test
	fun `does not offer overrides inside property initializers`() {
		val content =
			"""
			open class Base {
				open fun onCreate() {}
			}
			class Child : Base() {
				val result = onC
			}
			""".trimIndent()

		assertTrue(complete(content, "onC").isEmpty())
	}

	@Test
	fun `keeps four-space indentation in generated bodies`() {
		val content =
			"open class Base { open fun onCreate() {} }\n" +
				"class Child : Base() {\n" +
				"    onC\n" +
				"}"
		val items = complete(content, "onC")
		logCompletionItems("four-space indentation", items)
		val item = items.single()
		// The editor adds the line's own indentation to every line.
		assertTrue(item.insertText!!.contains("\n    super.onCreate()"))
		assertTrue(item.insertText!!.endsWith("\n}"))
	}

	@Test
	fun `preserves tab indentation in generated bodies`() {
		val content =
			"open class Base {\n" +
				"\topen fun onCreate() {}\n" +
				"}\n" +
				"class Child : Base() {\n" +
				"\tonC\n" +
				"}"
		val items = complete(content, "onC")
		logCompletionItems("tab indentation", items)
		val item = items.single()
		assertTrue(item.insertText!!.contains("\n\tsuper.onCreate()"))
		assertTrue(item.insertText!!.endsWith("\n}"))
	}

	@Test
	fun `a KDoc does not set the indentation of generated bodies`() {
		val content =
			"/**\n * A base.\n */\n" +
				"open class Base { open fun onCreate() {} }\n" +
				"class Child : Base() {\n" +
				"  onC\n" +
				"}"
		val item = complete(content, "onC").single()
		assertTrue(item.insertText!!.contains("\n  super.onCreate()"))
	}

	@Test
	fun `keeps qualified signature types when an existing alias uses the short name`() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		val content =
			"""
			package app
			import types.Payload as Data
			open class Base {
				open fun load(payload: types.Payload?) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()
		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(payload: types.Payload?)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun `offers overrides inside a local class declared in a function`() {
		val content =
			"""
			open class Base {
				open fun onCreate() {}
			}
			fun outer() {
				class Child : Base() {
					onC
				}
			}
			""".trimIndent()

		assertEquals("onCreate", complete(content, "onC").single().ideLabel)
	}

	@Test
	fun `offers overrides inside an anonymous object property initializer`() {
		val content =
			"""
			open class Base {
				open fun onCreate() {}
			}
			val child = object : Base() {
				onC
			}
			""".trimIndent()

		assertEquals("onCreate", complete(content, "onC").single().ideLabel)
	}

	@Test
	fun `filters candidates by the existing override declaration kind`() {
		val functionContent =
			"""
			open class Base {
				open val title: String = ""
				open fun tick() {}
			}
			class Child : Base() {
				override fun ti
			}
			""".trimIndent()
		val functionItems = complete(functionContent, "ti")
		logCompletionItems("function declaration kind", functionItems)
		assertEquals("tick", functionItems.single().ideLabel)

		val propertyContent =
			"""
			open class Base {
				open val title: String = ""
				open fun titleAction() {}
			}
			class Child : Base() {
				override val tit
			}
			""".trimIndent()
		val propertyItems = complete(propertyContent, "tit")
		logCompletionItems("property declaration kind", propertyItems)
		assertEquals("title", propertyItems.single().ideLabel)
	}

	@Test
	fun `forwards generic type parameters to concrete super calls`() {
		val content =
			"""
			open class Base {
				open fun <T> refresh() {}
			}
			class Child : Base() {
				ref
			}
			""".trimIndent()

		val items = complete(content, "ref")
		logCompletionItems("generic type parameters in super calls", items)
		val item = items.single()
		assertTrue(item.insertText!!.contains("super.refresh<T>()"))
	}

	@Test
	fun `keeps an imported type qualified when an inherited nested classifier shadows it`() {
		createSourceFile("TypesPayload.kt", "package types\nclass Payload")
		createSourceFile(
			"Base.kt",
			"""
			package app
			open class Base {
				class Payload
				open fun load(value: types.Payload) {}
			}
			""".trimIndent(),
		)
		val content =
			"""
			package app
			import types.Payload
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(value: types.Payload)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun `does not render identifiers starting with digits as bare names`() {
		assertEquals("`1abc`", renderIdentifier("1abc"))
		assertEquals("valid_name2", renderIdentifier("valid_name2"))
	}

	@Test
	fun `keeps qualified signature types shadowed by class type parameters`() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		val content =
			"""
			package app
			open class Base {
				open fun load(payload: types.Payload?) {}
			}
			class Child<Payload> : Base() {
				loa
			}
			""".trimIndent()
		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(payload: types.Payload?)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun `adds a trailing newline for imports in a root-package file`() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		val content =
			"""
			open class Base {
				open fun load(payload: types.Payload?) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()
		val ktFile = createSourceFile("Root.kt", content)
		val offset = content.lastIndexOf("loa") + 2
		val path = env.sourceRoots.first().resolve("Root.kt")
		val edits =
			analyzeMaybeDanglingForTest(ktFile) {
				val analysisContext =
					resolveAnalysisContext(env, path, ktFile, offset, "loa")
						?: return@analyzeMaybeDanglingForTest emptyList()
				val item =
					context(analysisContext) {
						mutableListOf<CompletionItem>().also { collectOverrideCompletions(it) }.single()
					}
				context(analysisContext) {
					(item.additionalEditHandler as OverrideCompletionEditHandler).computeEdits(ktFile, item)
				}
			}

		assertTrue(edits.isNotEmpty())
		assertTrue(edits.single().newText.endsWith("\n"))
		assertTrue(edits.single().newText.startsWith("import types.Payload\n"))
	}

	@Test
	fun `collects imports for qualified signature types`() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		val content =
			"""
			package app
			open class Base {
				open fun load(payload: types.Payload?) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()
		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(payload: Payload?)"))
		assertEquals(setOf("types.Payload"), (item.additionalEditHandler as OverrideCompletionEditHandler).imports)
	}

	@Test
	fun `keeps exclamation marks inside quoted parameter identifiers`() {
		val content =
			"""
			open class Base {
				open fun load(`value!`: String) {}
			}
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		val parsed = CodeSnippetParser.parse(item.insertText!!)
		val parsedText = parsed.items!!.filterIsInstance<PlainTextItem>().joinToString("") { it.text }
		assertTrue(parsedText.contains("load(`value!`: kotlin.String)"))
		assertTrue(parsedText.contains("super.load(`value!`)"))
		assertTrue(parsed.items!!.any { it is PlaceholderItem && it.definition.id == 0 })
	}

	@Test
	fun `writes the platform types of a Java member as Kotlin that overrides it`() {
		env.createFile(
			"src",
			"lib/Base.java",
			"""
			package lib;
			import java.util.List;
			import java.util.Map;
			public class Base {
				public List<String> load(Map<String, List<String>> value, String[] names, List<? extends Number> more) { return null; }
				public <T extends Comparable<T>> void loadSorted(List<T> items, int... order) {}
				void loadHidden() {}
			}
			""".trimIndent(),
		)
		val content = "package app\nclass Child : lib.Base() {\n\tloa\n}"

		val items = complete(content, "loa")

		assertEquals(listOf("load", "loadSorted"), items.map { it.ideLabel })
		for (item in items) {
			val source = content.replace("loa\n", CodeSnippetParser.parse(item.insertText!!).items.filterIsInstance<PlainTextItem>().joinToString("") { it.text } + "\n")
			val file = createSourceFile("Written${item.ideLabel}.kt", source)
			val errors =
				analyzeMaybeDanglingForTest(file) {
					file
						.collectDiagnostics(KaDiagnosticCheckerFilter.EXTENDED_AND_COMMON_CHECKERS)
						.filter { it.severity == KaSeverity.ERROR && it.factoryName != "REDECLARATION" && it.factoryName != "CLASSIFIER_REDECLARATION" }
						.map { "${it.factoryName}: ${it.defaultMessage}" }
				}
			assertEquals(source, emptyList<String>(), errors)
		}
	}

	@Test
	fun `offers package-private Java members in local classes and objects of the same package only`() {
		env.createFile("src", "lib/Base.java", "package lib; public class Base { void loadHidden() {} }")
		val local = "fun f() { class Child : lib.Base() {\n\tloa\n} }"
		val anonymous = "val child = object : lib.Base() {\n\tloa\n}"

		for (body in listOf(local, anonymous)) {
			assertEquals(listOf("loadHidden"), complete("package lib\n$body", "loa").map { it.ideLabel })
			assertEquals(emptyList<String>(), complete("package app\n$body", "loa").map { it.ideLabel })
		}
	}

	@Test
	fun `keeps qualified signature types when a Java superclass has a colliding nested classifier`() {
		env.createFile("src", "types/Payload.java", "package types; public class Payload {}")
		env.createFile(
			"src",
			"app/Base.java",
			"""
			package app;
			public class Base {
				public static class Payload {}
				public void load(types.Payload value) {}
			}
			""".trimIndent(),
		)
		val content =
			"""
			package app
			import types.Payload
			class Child : Base() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(value: types.Payload)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}

	@Test
	fun `keeps qualified signature types when a typealias names the superclass`() {
		createSourceFile("Payload.kt", "package types\nclass Payload")
		createSourceFile(
			"AliasBase.kt",
			"""
			package app
			open class Base {
				class Payload
				open fun load(value: types.Payload) {}
			}
			typealias BaseAlias = Base
			""".trimIndent(),
		)
		val content =
			"""
			package app
			import types.Payload
			class Child : BaseAlias() {
				loa
			}
			""".trimIndent()

		val item = complete(content, "loa").single()
		assertTrue(item.insertText!!.contains("load(value: types.Payload)"))
		assertTrue((item.additionalEditHandler as OverrideCompletionEditHandler).imports.isEmpty())
	}
}
