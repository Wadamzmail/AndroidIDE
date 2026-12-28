package dev.mutwakil.androidide.lsp.java.utils

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class JavaParserUtilsTest {
	@Test
	fun `statements newer than Java 11 are parsed`() {
		for (statement in listOf(
			"return switch (o) { case String s when s.isEmpty() -> 1; default -> 2; };",
			"int i = switch (e) { case A, B: yield 1; default: yield 2; };",
			"if (o instanceof String s) { }",
			"if (o instanceof P(int x, String y)) { }",
			"String s = \"\"\"\n  text\n  \"\"\";",
		)) {
			assertWithMessage(statement).that(runCatching { JavaParserUtils.parseStatement(statement) }.exceptionOrNull()).isNull()
		}
	}
}
