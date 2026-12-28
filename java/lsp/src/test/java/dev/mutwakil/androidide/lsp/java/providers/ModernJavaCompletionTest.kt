package dev.mutwakil.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.compiler.JavaLanguageLevel
import dev.mutwakil.androidide.lsp.java.models.JavaServerSettings
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.findAppModule
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import io.mockk.every
import io.mockk.mockk
import org.junit.AfterClass
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModernJavaCompletionTest {
	@Before
	fun setUp() = JavaLSPTest.setup()

	/** What is offered at the last `|` of [code] in a module of [level]. */
	private fun complete(
		code: String,
		level: Int = 21,
		preview: Boolean = false,
	): List<CompletionItem> {
		val languageLevel = JavaLanguageLevel(level, preview)
		val app = findAppModule()!!
		if (compiler?.languageLevel != languageLevel) {
			compiler?.close()
			compiler = object : JavaCompilerService(app) {
				override fun getLanguageLevel() = languageLevel
			}
		}
		val sibling = app.compileJavaSourceClasses.allSources().map { it.file }.first { it.startsWith(app.projectDirPath) }
		val file = sibling.resolveSibling("Modern.java").toFile()
		val marked = "package com.itsaky.test.app;\n$code"
		val offset = marked.lastIndexOf('|').also { check(it >= 0) }
		val before = marked.substring(0, offset)
		file.writeText(marked.removeRange(offset, offset + 1))
		return try {
			val position = Position(before.count { it == '\n' }, before.length - before.lastIndexOf('\n') - 1, offset)
			val params = CompletionParams(position, file.toPath(), ICancelChecker.NOOP)
			params.prefix = before.takeLastWhile { Character.isJavaIdentifierPart(it) || it == '.' }
			CompletionProvider()
				.reset(compiler, JavaServerSettings.getInstance(), null) {}
				.complete(params)
				.items
		} finally {
			file.delete()
		}
	}

	private fun List<CompletionItem>.labels() = map { it.ideLabel }

	private fun body(code: String) = "$SHAPES\nclass Modern { Object x; void f(Object o, Shape s, Color c) { $code } }"

	@Test
	fun `a checked type's members are offered`() {
		for (code in listOf(
			"boolean b = !(o instanceof String) || o.isEm|",
			"if (o instanceof String) { o.isEm| }",
			"if (c != null && (o instanceof String)) o.isEm|",
			"boolean b = o instanceof String && o.isEm|",
			"if (!(o instanceof String)) { return; } o.isEm|",
			"if (!(o instanceof String)) { } else { o.isEm| }",
			"while (o instanceof String) { o.isEm| }",
			"if (o.getClass() == String.class) { o.isEm| }",
			"Object r = o instanceof String ? o.isEm| : null;",
			"if (this.x instanceof String) { this.x.isEm| }",
		)) {
			assertWithMessage(code).that(complete(body(code), level = 8).labels()).contains("isEmpty")
		}
	}

	@Test
	fun `a type that may no longer hold is not offered`() {
		for (code in listOf(
			"if (o instanceof String) { } o.isEm|",
			"if (o instanceof String || c == null) { o.isEm| }",
			"if (!(o instanceof String)) { o.isEm| }",
			"if (o instanceof String) { o = c; o.isEm| }",
			"if (o instanceof String) { while (true) { o.isEm|\n o = c; } }",
			"if (this.x instanceof String) { o.isEm| }",
		)) {
			assertWithMessage(code).that(complete(body(code), level = 8).labels()).doesNotContain("isEmpty")
		}
	}

	@Test
	fun `a smart cast is inserted with the member`() {
		assertThat(applied("if (o instanceof String) { o.isEm| }")).contains("{ ((String) o).isEmpty() }")
		assertThat(applied("if (o instanceof String text) { o.isEm| }")).contains("{ text.isEmpty() }")
		assertThat(applied("switch (o) { case String text -> o.isEm|; default -> {} }")).contains("-> text.isEmpty();")
	}

	private fun applied(code: String): String {
		val item = complete(body(code)).first { it.ideLabel == "isEmpty" }
		val source = body(code)
		val index = source.lastIndexOf('|')
		val text = Content(source.removeRange(index, index + 1))
		// A real editor lays its text out in the background, which races the edits.
		val editor = mockk<CodeEditor>(relaxed = true)
		every { editor.snippetController.startSnippet(any(), any(), any()) } answers {
			val position = text.indexer.getCharPosition(firstArg<Int>())
			text.insert(position.line, position.column, "isEmpty()")
		}
		item.performCompletion(editor, text, text.indexer.getCharPosition(index))
		return text.toString()
	}

	@Test
	fun `a switch offers the enum constants it has left`() {
		assertThat(complete(body("switch (c) { case RED, | -> {} }"), 17).labels()).containsExactly("GREEN")
		assertThat(complete(body("int i = switch (c) { case R| -> 1; default -> 2; };"), 17).labels()).contains("RED")
		assertThat(complete(body("switch (c) { case RED: break; case |: }"), 8).labels()).containsExactly("GREEN")
	}

	@Test
	fun `a switch offers patterns for a sealed type`() {
		assertThat(complete(body("switch (s) { case Ci| }")).labels())
			.containsAtLeast("Circle circle", "Circle(double radius, String name)")
		assertThat(complete(body("int i = switch (s) { case Circle a -> 1; case |  };")).labels().filter { ' ' in it })
			.containsExactly("Box<?> box", "Box(var value)", "Shape.Dot dot", "null, default")
		assertThat(complete(body("switch (s) { case Circle a when a.radius() > 1 -> {} case Ci| }")).labels())
			.contains("Circle circle")
		assertThat(complete(body("switch (s) { case nu| }")).labels()).containsAtLeast("null", "null, default")
	}

	@Test
	fun `patterns in a switch need Java 21`() {
		assertThat(complete(body("switch (s) { case Ci| }"), 17).labels()).doesNotContain("Circle circle")
	}

	@Test
	fun `pattern variables are in scope`() {
		assertThat(complete(body("if (o instanceof Circle(double rad, var label)) { ra| }")).labels()).contains("rad")
		assertThat(complete(body("if (o instanceof Circle(double rad, var label)) { label.isEm| }")).labels()).contains("isEmpty")
		assertThat(complete(body("switch (s) { case Circle circ when ci| -> {} default -> {} }")).labels()).contains("circ")
	}

	@Test
	fun `a type variable offers the members of all its bounds`() {
		val code = "class Modern { <T extends Number & Comparable<T>> void f(T t) { t.| } }"
		assertThat(complete(code, 8).labels()).containsAtLeast("compareTo", "intValue")
	}

	@Test
	fun `a record offers its components once, and methods to override`() {
		val labels = complete("record Modern(int abc, String abd) { int g() { return ab| } }", 17).labels()
		assertThat(labels.filter { it == "abc" }).hasSize(2)
		val item = complete("record Modern(int abc) { toStr| }", 17).first { it.ideLabel == "toString" }
		assertThat(item.insertText).contains("@Override")
		assertThat(complete("class Modern extends java.util.ArrayList<String> { ensureCap| }", 8).first().insertText).contains("@Override")
		assertThat(complete("enum Modern { A; toStr| }", 17).first { it.ideLabel == "toString" }.insertText).contains("@Override")
	}

	@Test
	fun `keywords follow the language level`() {
		assertThat(complete("reco| class Modern {}", 17).labels()).contains("record")
		assertThat(complete("reco| class Modern {}", 11).labels()).doesNotContain("record")
		assertThat(complete("class Modern { reco| }", 17).labels()).contains("record")
		assertThat(complete("class Modern { seal| }", 17).labels()).contains("sealed")
		assertThat(complete("class Modern { seal| }", 16).labels()).doesNotContain("sealed")
		assertThat(complete(body("va|").replace(SHAPES, OLD_SHAPES), 11).labels()).contains("var")
		assertThat(complete(body("va|").replace(SHAPES, OLD_SHAPES), 8).labels()).doesNotContain("var")
		assertThat(complete(body("int i = switch (c) { default -> { yie| } };"), 17).labels()).contains("yield")
		assertThat(complete(body("yie|"), 17).labels()).doesNotContain("yield")
		assertThat(complete(body("switch (s) { case Circle a whe| }")).labels()).contains("when")
		assertThat(complete(body("whe|")).labels()).doesNotContain("when")
	}

	@Test
	fun `preview features need the setting`() {
		val unnamed = "Runnable r = () -> { try { o.hashCode(); } catch (Exception _) { o.hash| } };"
		assertThat(complete(body(unnamed), preview = true).labels()).contains("hashCode")
		assertThat(complete("voi|", preview = true).labels()).contains("void")
		assertThat(complete("voi|", preview = false).labels()).doesNotContain("void")
		// android.jar has no StringTemplate.
		assertThat(complete(body("ST|"), preview = true).labels()).doesNotContain("STR")
	}

	companion object {
		private var compiler: JavaCompilerService? = null

		@AfterClass
		@JvmStatic
		fun closeCompiler() {
			compiler?.close()
			compiler = null
		}

		private const val OLD_SHAPES = "interface Shape {} enum Color { RED, GREEN }"

		private const val SHAPES =
			"sealed interface Shape permits Circle, Box, Shape.Dot { final class Dot implements Shape {} }\n" +
				"record Circle(double radius, String name) implements Shape {}\n" +
				"record Box<T>(T value) implements Shape {}\n" +
				"enum Color { RED, GREEN }"
	}
}
