package dev.mutwakil.androidide.lsp.kotlin.hover

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.SectionKind
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySource
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.Test

class KotlinHoverTest : KtLspTest() {
	private var fileCount = 0

	/** The hover at the `|` in [marked]. */
	private fun hover(
		marked: String,
		librarySources: LibrarySourceFinder = { _, _, _ -> emptySequence() },
	): Hover? {
		// A package each, so that the declarations of one snippet do not clash with another's.
		if (!marked.startsWith("package")) return hover("package p${fileCount}\n$marked", librarySources)
		val offset = marked.indexOf('|').also { check(it >= 0) }
		val file = createSourceFile("Hover${fileCount++}.kt", marked.removeRange(offset, offset + 1))
		return analyze(file) {
			hoverTargetAt(file, offset)?.let { hoverOf(it, env.project, librarySources, ICancelChecker.NOOP) }
		}
	}

	private fun signature(marked: String) = hover(marked)?.signature

	@Test
	fun `a call shows the function's signature, documentation and class`() {
		val hover =
			hover(
				"""
				package a.b
				class Store {
					/**
					 * Finds [T] by its id.
					 * @param id the key
					 * @return null when missing
					 */
					suspend fun <T : Any> find(id: Int, fallback: List<T> = emptyList()): T? = null
				}
				suspend fun use(store: Store) { store.fi|nd<String>(1) }
				""".trimIndent(),
			)!!

		assertThat(hover.signature).isEqualTo(
			"suspend fun <T : Any> find(\n    id: Int,\n    fallback: List<T> = ...\n): T?",
		)
		assertThat(hover.language).isEqualTo("kotlin")
		assertThat(hover.container).isEqualTo("a.b.Store")
		assertThat(hover.documentation.description).isEqualTo("Finds `T` by its id.")
		assertThat(hover.documentation.sections.map { it.kind to it.entries })
			.containsExactly(
				SectionKind.PARAMETERS to listOf("`id` – the key"),
				SectionKind.RETURNS to listOf("null when missing"),
			).inOrder()
	}

	@Test
	fun `signatures leave out what Kotlin's defaults say`() {
		assertThat(signature("public final class |Plain")).isEqualTo("class Plain")
		assertThat(signature("interface A\nabstract class |B<out T> : A")).isEqualTo("abstract class B<out T> : A")
		assertThat(signature("interface A { fun |run() }")).isEqualTo("fun run()")
		assertThat(signature("internal data class |D(val a: Int)")).isEqualTo("internal data class D")
		assertThat(signature("enum class E { |ONE }")).isEqualTo("enum entry ONE")
		assertThat(signature("enum class |E : Runnable { ONE { override fun run() {} } }")).isEqualTo("enum class E : Runnable")
		assertThat(signature("annotation class |Note")).isEqualTo("annotation class Note")
		assertThat(signature("object |O")).isEqualTo("object O")
		assertThat(signature("typealias |Names = List<String>")).isEqualTo("typealias Names = List<String>")
		assertThat(signature("private var String.|last: Char\n\tget() = 'a'\n\tset(value) {}")).isEqualTo("private var String.last: Char")
		assertThat(signature("const val |MAX = 5")).isEqualTo("const val MAX: Int = 5")
		assertThat(signature("infix fun Int.|plusTwo(other: Int) = 2")).isEqualTo("infix fun Int.plusTwo(other: Int): Int")
	}

	@Test
	fun `local names show their type`() {
		val hover = hover("fun f() {\n\tval names = listOf(\"a\")\n\tprintln(na|mes)\n}")!!

		assertThat(hover.signature).isEqualTo("val names: List<String>")
		assertThat(hover.container).isNull()
	}

	@Test
	fun `a parameter and a constructor property are documented where they are declared`() {
		assertThat(hover("/** @param age in years */\nfun f(age: Int) = a|ge")!!.documentation.description).isEqualTo("in years")

		val type = "/**\n * A user.\n * @property name its name\n */\nclass User(val name: String)\n"
		assertThat(hover(type + "fun f(user: User) = user.na|me")!!.documentation.description).isEqualTo("its name")
		assertThat(hover(type + "val user = Us|er(\"\")")!!.documentation.description).isEqualTo("A user.")
	}

	@Test
	fun `an override without a comment takes the overridden one`() {
		val hover = hover("interface A {\n\t/** Runs. */\n\tfun run()\n}\nclass B : A {\n\toverride fun ru|n() {}\n}")!!

		assertThat(hover.signature).isEqualTo("override fun run()")
		assertThat(hover.documentation.description).isEqualTo("Runs.")
	}

	@Test
	fun `a library's Kotlin and Java declarations are documented from its sources`() {
		val asked = mutableListOf<String>()
		val sources: LibrarySourceFinder = { _, classFile, name ->
			asked += "$classFile $name"
			when {
				name == "listOf" ->
					sequenceOf(
						LibrarySource("Other.kt", "package kotlin.collections\n// listOf"),
						LibrarySource(
							"Collections.kt",
							"package kotlin.collections\n/** One. */\nfun <T> listOf(element: T): List<T> = TODO()\n" +
								"/** Many. */\nfun <T> listOf(vararg elements: T): List<T> = TODO()",
						),
					)

				name == "append" ->
					sequenceOf(
						LibrarySource(
							"StringBuilder.java",
							"package java.lang;\npublic final class StringBuilder {\n/** An {@code int}. */\npublic StringBuilder append(int i) {}\n" +
								"/** Text. */\npublic StringBuilder append(String str) {}\n}",
						),
					)

				else -> emptySequence()
			}
		}

		assertThat(hover("val a = list|Of(1, 2)", sources)!!.documentation.description).isEqualTo("Many.")
		assertThat(hover("val a = java.lang.StringBuilder().app|end(1)", sources)!!.documentation.description).isEqualTo("An `int`.")
		assertThat(asked.first()).isEqualTo("kotlin/collections/CollectionsKt.class listOf")
		assertThat(asked.last()).endsWith("java/lang/StringBuilder.class append")
	}

	@Test
	fun `overloads of a library are told apart by their types`() {
		fun documentationOf(
			call: String,
			file: String,
			source: String,
		) = hover(call) { _, _, _ -> sequenceOf(LibrarySource(file, source)) }!!.documentation.description

		val println =
			"package kotlin.io\n/** An Int. */\npublic fun println(message: Int) {}\n/** Anything. */\npublic fun println(message: Any?) {}"
		assertThat(documentationOf("fun f() { print|ln(\"\") }", "Console.kt", println)).isEqualTo("Anything.")
		assertThat(documentationOf("fun f() { print|ln(1) }", "Console.kt", println)).isEqualTo("An Int.")
		// The overload is in another file, whose documentation this is not.
		assertThat(documentationOf("fun f() { print|ln(1L) }", "Console.kt", println)).isEmpty()

		val sum =
			"package kotlin.collections\n/** Ints. */\nfun Iterable<Int>.sum(): Int = 0\n/** Longs. */\nfun Iterable<Long>.sum(): Long = 0\n" +
				"/** An array. */\nfun Array<out Int>.sum(): Int = 0"
		assertThat(documentationOf("val a = listOf(1L).su|m()", "Sum.kt", sum)).isEqualTo("Longs.")
		assertThat(documentationOf("val a = listOf(1L).su|m()", "Sum.kt", sum.substringBefore("/** Longs."))).isEmpty()

		val map =
			"package kotlin.collections\n/** With index. */\nfun <T, R> Iterable<T>.map(transform: (Int, T) -> R): List<R> = TODO()\n" +
				"/** Each. */\npublic inline fun <T, R> Iterable<T>.map(transform: (T) -> R): List<R> = TODO()"
		assertThat(documentationOf("val a = listOf(1).ma|p { it }", "Map.kt", map)).isEqualTo("Each.")
	}

	@Test
	fun `a definitely non-null parameter is matched`() {
		val source = "package kotlin.collections\n/** Adds. */\nfun <T> MutableCollection<in T & Any>.plusAssign(element: T & Any) {}"
		val file = KtPsiFactory(env.project).createFile(source)
		val written = file.declarations.filterIsInstance<KtNamedFunction>().single().valueParameters.single().typeReference!!.typeElement
		val main = createSourceFile("NonNull.kt", "package nonnull\nfun <T> f(value: T & Any, other: String) {}")
		val function = main.declarations.filterIsInstance<KtNamedFunction>().single()

		analyze(main) {
			val docs = DeclarationDocs(env.project, { _, _, _ -> emptySequence() }, ICancelChecker.NOOP)
			val (value, other) = function.symbol.valueParameters.map { it.returnType }
			assertThat(docs.isWrittenAs(value, written)).isTrue()
			assertThat(docs.isWrittenAs(other, written)).isFalse()
		}
	}

	@Test
	fun `Kotlin itself sees a tag inside a pre element`() {
		val file = KtPsiFactory(env.project).createFile("/**\n * <pre>\n * @param a b\n * </pre>\n */\nfun f(a: Int) {}")

		assertThat(file.declarations.single().docComment!!.getDefaultSection().findTagsByName("param")).hasSize(1)
	}

	@Test
	fun `a constructor is found at its keyword and at its start`() {
		val type = "class A {\n\t/** Empty. */\n\tprivate constructor()\n}"
		val keyword = hover(type.replace("constructor", "con|structor"))!!

		assertThat(keyword.signature).isEqualTo("private constructor A()")
		assertThat(keyword.documentation.description).isEqualTo("Empty.")
		assertThat(hover(type.replace("/**", "|/**"))).isEqualTo(keyword.copy(container = "p1.A"))
		assertThat(hover("class A {\n\tconstructor(a|: Int)\n}")!!.signature).isEqualTo("a: Int")
	}

	@Test
	fun `a caret that names nothing has no hover`() {
		assertThat(hover("val a = 1 // no|thing")).isNull()
		assertThat(hover("val a = miss|ing()")).isNull()
	}
}
