package dev.mutwakil.androidide.lsp.kotlin.stubs

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import kotlinx.coroutines.runBlocking
import org.junit.Test

internal class KotlinJavaStubGeneratorTest : KtLspTest() {
	@Test
	fun `generates Java facade methods and properties from top level declarations`() {
		createSourceFile(
			"Facade.kt",
			"""
			package sample
			fun greet(name: String): String = name
			fun String.repeatText(times: Int): String = repeat(times)
			val answer: Int = 42
			var enabled: Boolean = true
			private fun hidden(): Unit {}
			""".trimIndent(),
		)
		val path = env.sourceRoots.first().resolve("Facade.kt")

		val result = runBlocking { KotlinJavaStubGenerator.generate(env.ktSymbolIndex, path) }

		assertThat(result).isNotNull()
		val stub = requireNotNull(result).generatedStubs.getValue("sample/FacadeKt.java")
		assertThat(stub).contains("public static native java.lang.String greet(java.lang.String name);")
		assertThat(stub).contains("public static native java.lang.String repeatText(java.lang.String receiver, int times);")
		assertThat(stub).contains("public static native int getAnswer();")
		assertThat(stub).contains("public static native void setEnabled(boolean value);")
		assertThat(stub).doesNotContain("hidden")
	}

	@Test
	fun `generates ordinary class constructors members and JavaBean accessors`() {
		createSourceFile(
			"Greeter.kt",
			"""
			package sample
			open class Greeter(val prefix: String) {
				fun greet(name: String): String = prefix + name
				var enabled: Boolean = true
			var isReady: Boolean = true
			}
			""".trimIndent(),
		)
		val path = env.sourceRoots.first().resolve("Greeter.kt")

		val result = runBlocking { KotlinJavaStubGenerator.generate(env.ktSymbolIndex, path) }

		assertThat(result).isNotNull()
		val stub = requireNotNull(result).generatedStubs.getValue("sample/Greeter.java")
		assertThat(stub).contains("public Greeter(java.lang.String prefix) {}")
		assertThat(stub).contains("public native java.lang.String greet(java.lang.String name);")
		assertThat(stub).contains("public native java.lang.String getPrefix();")
		assertThat(stub).contains("public native boolean getEnabled();")
		assertThat(stub).contains("public native void setEnabled(boolean value);")
		assertThat(stub).contains("public native boolean isReady();")
		assertThat(stub).contains("public native void setReady(boolean value);")
	}

	@Test
	fun `omits data and value classes until their compiler generated ABI is modelled`() {
		createSourceFile(
			"SpecialClasses.kt",
			"""
			package sample
			data class User(val id: Int)
			@JvmInline value class UserId(val value: Int)
			""".trimIndent(),
		)
		val path = env.sourceRoots.first().resolve("SpecialClasses.kt")

		val result = runBlocking { KotlinJavaStubGenerator.generate(env.ktSymbolIndex, path) }

		assertThat(requireNotNull(result).generatedStubs).isEmpty()
	}

	@Test
	fun `maps nullable primitives and generic primitive arguments to boxed Java types`() {
		assertThat(JavaTypeMapper.render("kotlin.Int?")).isEqualTo("java.lang.Integer")
		assertThat(JavaTypeMapper.render("kotlin.collections.List<kotlin.Int>"))
			.isEqualTo("java.util.List<java.lang.Integer>")
		assertThat(JavaTypeMapper.render("kotlin.Int", isReturnType = true)).isEqualTo("int")
		assertThat(JavaTypeMapper.render("kotlin.Unit", isReturnType = true)).isEqualTo("void")
	}
}
