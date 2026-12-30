package dev.mutwakil.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertWithMessage
import com.google.googlejavaformat.java.Formatter
import com.google.googlejavaformat.java.JavaFormatterOptions
import org.junit.Test

class ModernJavaFormatTest {
	private fun format(body: String): String {
		val options = JavaFormatterOptions.builder().formatJavadoc(true).build()
		return Formatter(options).formatSource("class A{$body}")
	}

	@Test
	fun `modern syntax is formatted`() {
		for ((source, expected) in listOf(
			"record P(int x,String y) implements I{}" to "record P(int x, String y) implements I {}",
			"sealed interface S permits  X,Y{}" to "sealed interface S permits X, Y {}",
			"int f(Object o){return switch(o){case P(int x,var y) when x>1->1;default->2;};}" to
				"case P(int x, var y) when x > 1 -> 1;",
			"int f(Object o){return switch(o){case String s->1;case null,default->2;};}" to "case null, default -> 2;",
			"void f(E e){switch(e){case A,B->{}default->{}}}" to "case A, B -> {}",
			"void f(Object o){if(o instanceof P(P(var a,var b),var c)){}}" to "if (o instanceof P(P(var a, var b), var c)) {",
			"void f(Object o){if(o instanceof P(_,String s)){}}" to "o instanceof P(_, String s)",
			"void f(){try{}catch(Exception _){}}" to "catch (Exception _)",
			"int f(E e){return switch(e){default->{yield 1;}};}" to "yield 1;",
			"String s=\"\"\"\n  hi\n  \"\"\";" to "\"\"\"\n  hi\n  \"\"\";",
		)) {
			assertWithMessage(source).that(format(source)).contains(expected)
		}
	}

	@Test
	fun `string templates are formatted`() {
		assertWithMessage("template").that(format("String f(int a){return STR.\"x\\{a+1} y\\{a}\";}"))
			.contains("return STR.\"x\\{a+1} y\\{a}\";")
	}
}
