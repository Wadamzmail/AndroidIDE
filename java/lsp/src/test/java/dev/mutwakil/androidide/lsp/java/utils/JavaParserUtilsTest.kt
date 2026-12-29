package dev.mutwakil.androidide.lsp.java.utils

import com.github.javaparser.ParseProblemException
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import openjdk.source.tree.LiteralTree
import openjdk.source.tree.Tree
import org.junit.Test

class JavaParserUtilsTest {
	@Test
	fun `statements newer than Java 11 are parsed`() {
		for (statement in listOf(
			"return switch (o) { case String s when s.isEmpty() -> 1; default -> 2; };",
			"int i = switch (e) { case A, B: yield 1; default: yield 2; };",
			"return switch (o) { case P(int x, var y) when x > 1 -> 1; default -> 2; };",
			"switch (o) { case P(int x, _) -> { } case Q _ -> { } }",
			"enum E { A }",
			"if (o instanceof String s) { }",
			"if (o instanceof P(int x, String y)) { }",
			"String s = \"\"\"\n  text\n  \"\"\";",
		)) {
			assertWithMessage(statement).that(runCatching { JavaParserUtils.parseStatement(statement) }.exceptionOrNull()).isNull()
		}
	}

	@Test
	fun `a statement with an error is refused`() {
		assertThat(runCatching { JavaParserUtils.parseStatement("if (true) { return 1 + ; }") }.exceptionOrNull())
			.isInstanceOf(ParseProblemException::class.java)
	}

	private fun literal(value: Any?): String {
		val kind = if (value == null) Tree.Kind.NULL_LITERAL else Tree.Kind.STRING_LITERAL
		val tree =
			mockk<LiteralTree> {
				every { this@mockk.kind } returns kind
				every { this@mockk.value } returns value
			}
		return requireNotNull(JavaParserUtils.toLiteralExpression(tree)).toString()
	}

	@Test
	fun `literals are written as Java source`() {
		assertThat(literal("say \"hi\"\n")).isEqualTo("\"say \\\"hi\\\"\\n\"")
		assertThat(literal('\'')).isEqualTo("'\\''")
		assertThat(literal(5_000_000_000L)).isEqualTo("5000000000L")
		assertThat(literal(1.5f)).isEqualTo("1.5f")
		assertThat(literal(2.0)).isEqualTo("2.0")
		assertThat(literal(null)).isEqualTo("null")
	}
}
