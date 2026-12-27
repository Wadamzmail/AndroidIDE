package dev.mutwakil.androidide.lsp.java.compiler

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.compat.Java8Compat
import jdkx.lang.model.type.MirroredTypeException
import openjdk.source.util.JavacTask
import openjdk.tools.javac.api.JavacTool
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.util.Optional
import kotlin.reflect.KClass

annotation class Inner(
	val value: Int,
)

enum class Level { LOW, HIGH }

annotation class Sample(
	val name: String,
	val count: Int = 3,
	val ids: IntArray = [1, 2],
	val level: Level = Level.LOW,
	val inner: Inner = Inner(7),
	val names: Array<String> = [],
)

annotation class WithClass(
	val value: KClass<*>,
)

@Sample(name = "a", ids = [4, 5], level = Level.HIGH)
private class Annotated

/** The replacements for what the bundled JDK tools took from newer JDKs, against the JDK's own. */
class JdkToolsOnJava8Test {
	@get:Rule
	val tmp = TemporaryFolder()

	private fun <A : Annotation> annotationInSource(
		type: Class<A>,
		use: String,
	): A {
		val source =
			tmp.newFile("Source.java").apply {
				writeText(
					"""
					package dev.mutwakil.androidide.lsp.java.compiler;
					@interface Inner { int value(); }
					enum Level { LOW, HIGH }
					@interface Sample {
						String name();
						int count() default 3;
						int[] ids() default {1, 2};
						Level level() default Level.LOW;
						Inner inner() default @Inner(7);
						String[] names() default {};
					}
					@interface WithClass { Class<?> value(); }
					$use class Source {}
					""".trimIndent(),
				)
			}
		val tool = JavacTool.create()
		tool.getStandardFileManager(null, null, null).use { files ->
			val task =
				tool.getTask(null, files, null, CompileBatch.ANALYSIS_FLAGS.toList(), null, files.getJavaFileObjects(source))
					as JavacTask
			task.analyze()
			return task.elements
				.getTypeElement("dev.mutwakil.androidide.lsp.java.compiler.Source")
				.getAnnotation(type)
		}
	}

	@Test
	fun `an annotation read from source equals the JDK's own`() {
		val expected = Annotated::class.java.getAnnotation(Sample::class.java)!!
		val actual =
			annotationInSource(Sample::class.java, "@Sample(name = \"a\", ids = {4, 5}, level = Level.HIGH)")

		assertThat(actual.ids.toList()).containsExactly(4, 5).inOrder()
		assertThat(actual.inner.value).isEqualTo(7)
		assertThat(actual == expected).isTrue()
		assertThat(expected == actual).isTrue()
		assertThat(actual.hashCode()).isEqualTo(expected.hashCode())
		assertThat(actual.toString()).contains("name=\"a\"")
	}

	@Test
	fun `an annotation with another value is not equal`() {
		val other = annotationInSource(Sample::class.java, "@Sample(name = \"b\", ids = {4, 5}, level = Level.HIGH)")

		assertThat(other == Annotated::class.java.getAnnotation(Sample::class.java)).isFalse()
	}

	@Test
	fun `changing a returned array does not change the annotation`() {
		val annotation = annotationInSource(Sample::class.java, "@Sample(name = \"a\")")
		annotation.ids[0] = 99

		assertThat(annotation.ids.toList()).containsExactly(1, 2).inOrder()
	}

	@Test
	fun `reading a class element throws the exception that has its type`() {
		val annotation = annotationInSource(WithClass::class.java, "@WithClass(String.class)")

		val thrown = assertThrows(MirroredTypeException::class.java) { annotation.value }
		assertThat(thrown.typeMirror.toString()).isEqualTo("java.lang.String")
	}

	@Test
	@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
	fun `string methods match the JDK's`() {
		// U+2003 is whitespace that trim() keeps, U+00A0 is not whitespace, U+0001 is what trim() cuts.
		for (s in listOf("", " ", "a", " a b ", "\t\n a", "\u2003a\u2003", "\u00a0a\u00a0", "\u0001a\u0001", " \ud83d\ude00 ")) {
			val jdk = s as java.lang.String
			assertThat(Java8Compat.isBlank(s)).isEqualTo(jdk.isBlank)
			assertThat(Java8Compat.strip(s)).isEqualTo(jdk.strip())
			assertThat(Java8Compat.stripLeading(s)).isEqualTo(jdk.stripLeading())
			assertThat(Java8Compat.stripTrailing(s)).isEqualTo(jdk.stripTrailing())
		}
	}

	@Test
	fun `collections cannot be changed`() {
		assertThrows(UnsupportedOperationException::class.java) { Java8Compat.listOf("a").add("b") }
		assertThrows(UnsupportedOperationException::class.java) { Java8Compat.setOf("a").add("b") }
		assertThat(Java8Compat.stream(Optional.of("a")).count()).isEqualTo(1)
		assertThat(Java8Compat.stream(Optional.empty<String>()).count()).isEqualTo(0)
	}

	@Test
	fun `index and stream helpers keep their limits`() {
		assertThat(Java8Compat.checkFromIndexSize(1, 2, 3)).isEqualTo(1)
		for ((from, size) in listOf(2 to 2, -1 to 1, 0 to -1, Int.MAX_VALUE to 1)) {
			assertThrows(IndexOutOfBoundsException::class.java) { Java8Compat.checkFromIndexSize(from, size, 3) }
		}
		val bytes = byteArrayOf(1, 2, 3)
		assertThat(Java8Compat.readNBytes(ByteArrayInputStream(bytes), 2)).isEqualTo(byteArrayOf(1, 2))
		assertThat(Java8Compat.readNBytes(ByteArrayInputStream(bytes), 9)).isEqualTo(bytes)
	}
}
