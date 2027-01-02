package dev.mutwakil.androidide.lsp.kotlin.navigation

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.KotlinLanguageServer
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.lsp.models.JavaDeclaration.Companion.CONSTRUCTOR
import dev.mutwakil.androidide.progress.ICancelChecker
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Test

class JavaDeclarationLookupTest : KtLspTest() {
	override val enableParserEventSystem = true

	/** The real request, on this test's environment instead of a project's. */
	private val server by lazy {
		mockk<KotlinLanguageServer> {
			every { compilationEnvironmentFor(any()) } returns env
			coEvery { findJavaDeclaration(any(), any(), any(), any()) } answers { callOriginal() }
		}
	}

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

		fun on(date: java.util.Date) = 1

		fun on(date: java.sql.Date) = 2
		""".trimIndent()

	/** The source text from the found place to the end of its line. */
	private fun find(
		classes: String,
		member: String? = null,
		vararg parameters: String,
		isMethod: Boolean = true,
		isExact: Boolean = false,
	): String? {
		createSourceFile("User.kt", text)
		val file = env.sourceRoots.first().resolve("User.kt")
		val types = if (member == null || !isMethod) null else parameters.toList()
		val declaration = JavaDeclaration(classes.split('.'), member, types)
		val location = runBlocking { server.findJavaDeclaration(file, declaration, ICancelChecker.NOOP, isExact) } ?: return null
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
	fun `tells types of the same simple name apart`() {
		assertThat(find("Tools", "on", "java.util.Date")).endsWith("= 1")
		assertThat(find("Tools", "on", "java.sql.Date")).endsWith("= 2")
	}

	@Test
	fun `finds a member whose parameters are unknown`() {
		assertThat(find("User", "greet", isMethod = false)).startsWith("greet(times")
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

	@Test
	fun `an exact lookup leads to nothing else`() {
		assertThat(find("User", isExact = true)).startsWith("User(val name")
		assertThat(find("User", "getName", isExact = true)).startsWith("name: String")
		assertThat(find("User", "greet", "List", "String[]", isExact = true)).startsWith("greet(names")
		assertThat(find("User", CONSTRUCTOR, "int", isExact = true)).startsWith("constructor(id")
		assertThat(find("User", "Companion", isMethod = false, isExact = true)).startsWith("companion object")

		assertThat(find("Tools", "on", "java.sql.Date", isExact = true)).endsWith("= 2")
		assertThat(find("Tools", "on", "java.time.Date", isExact = true)).isNull()
		assertThat(find("Tools", "on", "sql.Date", isExact = true)).isNull()
		assertThat(find("User", "deletedSince", isExact = true)).isNull()
		assertThat(find("User", "greet", "long", isExact = true)).isNull()
		assertThat(find("User", "copy", "String", "boolean", isExact = true)).isNull()
		assertThat(find("User.Deleted", isExact = true)).isNull()
		assertThat(find("Tools", isExact = true)).isNull()
	}
}
