package dev.mutwakil.androidide.lsp.kotlin.navigation

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.lsp.models.JavaDeclaration.Companion.CONSTRUCTOR
import dev.mutwakil.androidide.progress.ICancelChecker
import kotlinx.coroutines.runBlocking
import org.junit.Test

class JavaDeclarationLookupTest : KtLspTest() {
	override val enableParserEventSystem = true

	private val text =
		"""
		@file:JvmName("Tools")
		package p

		data class User(val name: String, var isAdmin: Boolean) {
			constructor(id: Int) : this("", id == 0)

			fun greet(times: Int) = Unit

			fun greet(names: List<String>, vararg rest: String) = Unit

			@JvmName("renamed")
			fun original() = Unit

			class Address<T>(val street: T) {
				fun move(to: T) = Unit
			}

			companion object {
				const val LIMIT = 1

				@JvmStatic
				fun create() = User(1)
			}
		}

		fun String.shout() = uppercase()
		""".trimIndent()

	/** The source text from the found place to the end of its line. */
	private fun find(
		classes: String,
		member: String? = null,
		vararg parameters: String,
		isMethod: Boolean = true,
	): String? {
		createSourceFile("User.kt", text)
		val file = env.sourceRoots.first().resolve("User.kt")
		val types = if (member == null || !isMethod) null else parameters.toList()
		val declaration = JavaDeclaration(classes.split('.'), member, types)
		val location = runBlocking { context(env) { findJavaDeclaration(file, declaration, ICancelChecker.NOOP) } } ?: return null
		assertThat(location.file).isEqualTo(file)
		return text.substring(location.range.start.index).lineSequence().first()
	}

	@Test
	fun `finds classes`() {
		assertThat(find("User")).startsWith("User(val name")
		assertThat(find("User.Address")).startsWith("Address<T>")
		assertThat(find("Missing")).isNull()
	}

	@Test
	fun `finds a property by its accessors`() {
		assertThat(find("User", "getName")).startsWith("name: String")
		assertThat(find("User", "setAdmin", "boolean")).startsWith("isAdmin: Boolean")
	}

	@Test
	fun `finds the overload that was called`() {
		assertThat(find("User", "greet", "int")).startsWith("greet(times")
		assertThat(find("User", "greet", "List", "String[]")).startsWith("greet(names")
		assertThat(find("User.Address", "move", "T")).startsWith("move(to")
		assertThat(find("User", CONSTRUCTOR, "int")).startsWith("constructor(id")
		assertThat(find("User", CONSTRUCTOR, "String", "boolean")).startsWith("(val name")
	}

	@Test
	fun `finds declarations Java knows by another name or in another class`() {
		assertThat(find("User", "renamed")).startsWith("original()")
		assertThat(find("User", "create")).startsWith("create()")
		assertThat(find("User", "LIMIT", isMethod = false)).startsWith("LIMIT = 1")
		assertThat(find("User", "Companion", isMethod = false)).startsWith("companion object")
		assertThat(find("Tools", "shout", "String")).startsWith("shout()")
	}

	@Test
	fun `leads to the class, or the file, from what has no declaration`() {
		assertThat(find("User", "copy", "String", "boolean")).startsWith("(val name")
		assertThat(find("User", "deletedSince")).startsWith("User(val name")
		assertThat(find("User.Deleted", "member")).startsWith("User(val name")
		assertThat(find("Tools")).startsWith("@file:JvmName")
	}
}
