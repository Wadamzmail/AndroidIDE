package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideCompletionProviderTest : KtLspTest() {
	private fun complete(
		content: String,
		prefix: String,
	): List<CompletionItem> {
		val ktFile = createSourceFile("Main.kt", content)
		val offset = content.lastIndexOf(prefix) + prefix.length - 1
		val path = env.sourceRoots.first().resolve("Main.kt")
		return analyzeMaybeDanglingForTest(ktFile) {
			val analysisContext = resolveAnalysisContext(env, path, ktFile, offset, prefix)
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

		val item = complete(content, "onC").single()
		assertEquals("onCreate", item.ideLabel)
		assertTrue(item.insertText!!.startsWith("override fun onCreate(state: String?)"))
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

		val item = complete(content, "req").single()
		assertTrue(item.insertText!!.contains("override fun required(value: Int): String"))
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

		val item = complete(content, "tit").single()
		assertTrue(item.insertText!!.startsWith("title: String"))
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

		val item = complete(content, "in").single()
		assertTrue(item.insertText!!.startsWith("override fun \\`in\\`(\\`when\\`: String)"))
		assertTrue(item.insertText!!.contains("super.\\`in\\`(\\`when\\`)"))
		assertTrue(item.insertText!!.contains("\\$0"))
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

		val item = complete(content, "sen").single()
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

		val item = complete(content, "Bui").single()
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
		val content =
			"""
			open class Base {
				open fun `cashpackage dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.resolveAnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideCompletionProviderTest : KtLspTest() {
	private fun complete(
		content: String,
		prefix: String,
	): List<CompletionItem> {
		val ktFile = createSourceFile("Main.kt", content)
		val offset = content.lastIndexOf(prefix) + prefix.length - 1
		val path = env.sourceRoots.first().resolve("Main.kt")
		return analyzeMaybeDanglingForTest(ktFile) {
			val analysisContext = resolveAnalysisContext(env, path, ktFile, offset, prefix)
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

		val item = complete(content, "onC").single()
		assertEquals("onCreate", item.ideLabel)
		assertTrue(item.insertText!!.startsWith("override fun onCreate(state: String?)"))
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

		val item = complete(content, "req").single()
		assertTrue(item.insertText!!.contains("override fun required(value: Int): String"))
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

		val item = complete(content, "tit").single()
		assertTrue(item.insertText!!.startsWith("title: String"))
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

		val item = complete(content, "in").single()
		assertTrue(item.insertText!!.startsWith("override fun \\`in\\`(\\`when\\`: String)"))
		assertTrue(item.insertText!!.contains("super.\\`in\\`(\\`when\\`)"))
		assertTrue(item.insertText!!.contains("\\$0"))
	}

() {}
			}
			class Child : Base() {
				cas
			}
			""".trimIndent()

		val item = complete(content, "cas").single()
		assertTrue(item.insertText!!.contains("cash\\$"))
		assertTrue(item.insertText!!.contains("\\$0"))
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

		val title = complete(content, "tit").single()
		assertTrue(title.insertText!!.contains("override val title: String"))
		assertTrue(title.insertText!!.contains("get() = super.title"))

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
		assertTrue(count.insertText!!.contains("override var count: Int"))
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
		val item = complete(content, "onC").single()
		assertTrue(item.insertText!!.contains("\n        super.onCreate()"))
		assertTrue(item.insertText!!.endsWith("\n    }"))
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
		val item = complete(content, "onC").single()
		assertTrue(item.insertText!!.contains("\n\t\tsuper.onCreate()"))
		assertTrue(item.insertText!!.endsWith("\n\t}"))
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
		assertEquals("tick", complete(functionContent, "ti").single().ideLabel)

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
		assertEquals("title", complete(propertyContent, "tit").single().ideLabel)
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

		val item = complete(content, "ref").single()
		assertTrue(item.insertText!!.contains("super.refresh<T>()"))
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
				val analysisContext = resolveAnalysisContext(env, path, ktFile, offset, "loa")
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
}
