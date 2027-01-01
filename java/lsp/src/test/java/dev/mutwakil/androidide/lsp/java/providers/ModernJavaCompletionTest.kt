package dev.mutwakil.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.compiler.JavaLanguageLevel
import dev.mutwakil.androidide.lsp.java.models.JavaServerSettings
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.lsp.models.CompletionResult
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
	): List<CompletionItem> = completeAll(code, level, preview).items

	private fun completeAll(
		code: String,
		level: Int = 21,
		preview: Boolean = false,
	): CompletionResult {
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
		} finally {
			file.delete()
		}
	}

	private fun List<CompletionItem>.labels() = map { it.ideLabel }

	private fun body(code: String) = "$SHAPES\nclass Modern { Object x; static class Holder { Object value; } void f(Object o, Shape s, Color c, Holder h) { $code } }"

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
			"if (h.value instanceof String) { h = new Holder(); h.value.isEm| }",
			"if (o instanceof String) { o /* here */ .isEm| }",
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

	@Test
	fun `a smart cast keeps to what was checked`() {
		assertThat(applied("if (o instanceof String) { o .isEm| }")).contains("{ ((String) o) .isEmpty() }")
		assertThat(applied("if (o instanceof String) { o\n.isEm| }")).contains("{ ((String) o)\n.isEmpty() }")
		assertThat(applied("if (h.value instanceof String) { h.value.isEm| }")).contains("{ ((String) h.value).isEmpty() }")
		assertThat(applied("if (o instanceof String text) { text = null; o.isEm| }")).contains("((String) o).isEmpty()")
		assertThat(applied("if (o instanceof String text) { new Object() { Object text; boolean e = o.isEm|; }; }"))
			.contains("((String) o).isEmpty()")
		assertThat(applied("if (o instanceof String) { class String {} o.isEm| }")).contains("((java.lang.String) o).isEmpty()")
		assertThat(complete(body("if (o instanceof String) { class String {} class java {} o.isEm| }")).labels()).doesNotContain("isEmpty")
		assertThat(applied("if (o instanceof String) { class String {} Object java = null; o.isEm| }"))
			.contains("((java.lang.String) o).isEmpty()")
		assertThat(complete(body("class Local { int only; } if (o instanceof Local) { o.onl| }")).labels()).contains("only")
		assertThat(complete(body("switch (o) { case String text -> { o = c; o.isEm| } default -> {} }")).labels())
			.doesNotContain("isEmpty")
	}

	private fun field(code: String) =
		"class Holder { final Object value = \"\"; }\nclass Modern { private Holder kept; private Object made, other, outer; Modern() { made = 1; this.other = 1; } " +
			"Modern(Modern m) { m.other = 1; } class Inner { Inner() { outer = 1; } } " +
			"static class Trigger { static Object field = new Modern(); } void set() { x = 1; y = 1; } static Object own = new Modern(); private static Object y; void log() {} private Object once = \"\"; Object open = \"\"; private Object x; void f(Object o, Holder h) { $code } }"

	@Test
	fun `a field keeps its type until something may change it`() {
		for (code in listOf(
			"if (o instanceof String) { set(); o.isEm| }",
			"if (once instanceof String) { log(); once.isEm| }",
			"if (x instanceof String) { x.isEm| }",
			"if (x instanceof String) { Runnable r = () -> set(); x.isEm| }",
			"if (x instanceof String) { Runnable r = () -> { x = 1; }; x.isEm| }",
			"if (made instanceof String) { new Modern(); made.isEm| }",
			"if (x instanceof String) { x = x.isEm| }",
			"if (x instanceof String) { for (int i : new int[1]) {} x.isEm| }",
			"Integer i = 1; if (x instanceof String) { Object n = \"a\" + 1 + i; x.isEm| }",
			"if (x instanceof String) { try (AutoCloseable r = () -> { x = 1; }) { x.isEm| } }",
			"if (y instanceof String) { Object n = own; y.isEm| }",
			"if (o instanceof String) { o = o.isEm| }",
			"if (x instanceof String) { f(x.isEm|, h) }",
		)) {
			assertWithMessage(code).that(complete(field(code), 8).labels()).contains("isEmpty")
		}
		for (code in listOf(
			"if (x instanceof String) { set(); x.isEm| }",
			"if (open instanceof String) { log(); open.isEm| }",
			"if (x instanceof String) { Runnable r = () -> { x = 1; }; r.run(); x.isEm| }",
			"if (other instanceof String) { new Modern(this); other.isEm| }",
			"if (outer instanceof String) { new Inner(); outer.isEm| }",
			"if (x instanceof String) { Object n = Trigger.field; x.isEm| }",
			"if (x instanceof String) { Runnable r = () -> set(); r.run(); x.isEm| }",
			"if (x instanceof String) { try (AutoCloseable r = () -> { x = 1; }) {} x.isEm| }",
			"if (x instanceof String) { try (AutoCloseable r = () -> { x = 1; }) {} finally { x.isEm| } }",
			"Iterable<String> i = () -> { x = 1; return null; }; if (x instanceof String) { for (String s : i) { x.isEm| } }",
			"if (x instanceof String) { Object n = \"a\" + h; x.isEm| }",
			"String n = \"\"; if (x instanceof String) { n += h; x.isEm| }",
			"} static class Nested { void n() { if (y instanceof String) { Object n = own; y.isEm| } }",
			"} static { Nested.z = 1; } static class Nested { static Object z; void n() { if (z instanceof String) { Object n = own; z.isEm| } }",
			"if (x instanceof String) { Runnable r = () -> { set(); boolean e = x.isEm|; }; }",
			"if (h.value instanceof String) { Object a = new Object() { Holder h; boolean e = h.value.isEm|; }; }",
			"if (kept.value instanceof String) { Holder kept = h; kept.value.isEm| }",
			"if (once instanceof String) { Object a = new Modern() { boolean e = once.isEm|; }; }",
		)) {
			assertWithMessage(code).that(complete(field(code), 8).labels()).doesNotContain("isEmpty")
		}
		val accessor = "if (x instanceof String) { if (o instanceof Reset(int a)) {} x.isEm| } } record Reset(int a) { public int a() { new Modern().set(); return a; } } {"
		assertThat(complete(field(accessor)).labels()).doesNotContain("isEmpty")
		val template = { code: String -> complete(field("if (x instanceof String) { $code }"), preview = true).labels() }
		assertThat(template("Object n = h.\"\\{o}\"; x.isEm|")).doesNotContain("isEmpty")
		assertThat(template("StringTemplate.Processor<Object, RuntimeException> p = t -> x = 1; Object n = p.\"\\{o}\"; x.isEm|")).doesNotContain("isEmpty")
		assertThat(template("Runnable r = () -> { Object n = h.\"\\{o}\"; }; x.isEm|")).contains("isEmpty")
	}

	@Test
	fun `a cast has no this or super`() {
		val code = "class Modern { void f(Object o) { if (o instanceof Modern) { o.| } } }"
		assertThat(complete(code, 8).labels()).contains("f")
		assertThat(complete(code, 8).labels()).containsNoneOf("this", "super")
	}

	@Test
	fun `a field and a method of one name are both offered`() {
		val code = "class Modern { int value() { return 0; } static class Sub extends Modern { int value; } void f(Modern b) { if (b instanceof Sub) { b.val| } } }"
		assertThat(complete(code, 8).filter { it.ideLabel == "value" }.map { it.completionKind }.toSet()).hasSize(2)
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
		assertThat(complete(body("switch (s) { case nu| -> {} default -> {} }")).labels()).contains("null")
		assertThat(complete(body("switch (s) { case nu| -> {} default -> {} }")).labels()).doesNotContain("null, default")
		for (guard in listOf("", "when true")) {
			assertThat(complete(body("switch (s) { case Shape a $guard -> {} case nu| }")).labels()).doesNotContain("null, default")
		}
		assertThat(complete(body("switch (s) { case Shape a when o == null -> {} case nu| }")).labels()).contains("null, default")
	}

	@Test
	fun `a label that an earlier one rules out is not offered`() {
		assertThat(complete(body("switch (s) { default -> {} case Ci| -> {} }")).labels()).doesNotContain("Circle circle")
		assertThat(complete(body("switch (s) { default -> {} case nu| -> {} }")).labels()).containsNoneOf("null", "null, default")
		assertThat(complete(body("switch (s) { case Circle() -> {} case Ci| -> {} }")).labels())
			.contains("Circle(double radius, String name)")
		assertThat(complete(body("switch (s) { case Circle(double a, var b) -> {} case Ci| -> {} }")).labels())
			.doesNotContain("Circle(double radius, String name)")
		assertThat(complete(body("switch (s) { case Circle(double a, var b) -> {} case Ci| -> {} }")).labels()).contains("Circle circle")
		assertThat(complete(body("switch (s) { case Circle(double a, var b) when a > 1 -> {} case Ci| -> {} }")).labels())
			.contains("Circle(double radius, String name)")
		val variable = { bound: String, label: String ->
			"$SHAPES\nclass Modern { <T extends $bound> void f(T t, int i, int[] a) { $label } }"
		}
		assertThat(complete(variable("Object", "switch (t) { default -> {} case nu| -> {} }")).labels()).doesNotContain("null")
		assertThat(complete(variable("Object", "switch (a) { default -> {} case nu| -> {} }")).labels()).doesNotContain("null")
		assertThat(complete(variable("Object", "switch (i) { case nu| -> {} }")).labels()).doesNotContain("null")
		assertThat(complete(variable("Object", "switch (t) { case nu| -> {} default -> {} }")).labels()).contains("null")
		assertThat(complete(variable("Object", "switch (a) { case nu| -> {} default -> {} }")).labels()).contains("null")
		assertThat(complete(variable("Shape", "switch (t) { case Ci| -> {} }")).labels()).contains("Circle circle")
		assertThat(complete(variable("Color", "switch (t) { case RE| -> {} }")).labels()).doesNotContain("RED")
		val both = complete("interface Marker {} " + variable("Shape & Marker", "switch (t) { case | -> {} }").replace("implements Shape {}\nrecord Box", "implements Shape, Marker {}\nrecord Box")).labels()
		assertThat(both).contains("Circle circle")
		assertThat(both).doesNotContain("Box<?> box")
		val concrete = { end: String ->
			"sealed class Base permits Sub {} final class Sub extends Base {}\nclass Modern { void f(Base b) { switch (b) { case | -> {} $end } } }"
		}
		assertThat(complete(concrete("")).labels()).containsAtLeast("Base base", "Sub sub")
		assertThat(complete(concrete("default -> {}")).labels()).contains("Sub sub")
		assertThat(complete(concrete("default -> {}")).labels()).doesNotContain("Base base")
	}

	@Test
	fun `a label that would leave nothing to a later one is not offered`() {
		val labels = { later: String -> complete(body("switch (s) { case Ci| -> {} $later -> {} }")).labels() }
		assertThat(labels("case Shape a")).containsAtLeast("Circle circle", "Circle(double radius, String name)")
		assertThat(labels("case Circle a")).contains("Circle(double radius, String name)")
		assertThat(labels("case Circle a")).doesNotContain("Circle circle")
		assertThat(labels("case Circle a when o == null")).doesNotContain("Circle circle")
		assertThat(labels("case Circle(double a, var b) when a > 1")).containsNoneOf("Circle circle", "Circle(double radius, String name)")
		val constant = "sealed interface I permits E {} enum E implements I { ONE }\nclass Modern { void f(I i) { switch (i) { case | -> {} case E.ONE -> {} } } }"
		assertThat(complete(constant).labels()).doesNotContain("E e")
		val variable = "sealed class Base permits Sub {} final class Sub extends Base {}\n" +
			"class Modern { <T extends Base> void f(T t) { switch (t) { case | -> {} case T other -> {} } } }"
		assertThat(complete(variable).labels()).contains("Sub sub")
		assertThat(complete(variable).labels()).doesNotContain("Base base")
	}

	@Test
	fun `a trimmed list of labels is still incomplete`() {
		for (selector in listOf("new int[0]", "1", "o")) {
			assertWithMessage(selector).that(completeAll(body("switch ($selector) { case S| -> {} }")).isIncomplete).isTrue()
		}
	}

	@Test
	fun `a pattern names the type it means`() {
		assertThat(complete(body("class Circle {} switch (s) { case Ci| }")).labels())
			.contains("com.itsaky.test.app.Circle circle")
		assertThat(complete(body("class String {} switch (s) { case Ci| }")).labels()).contains("Circle(double radius, var name)")
		assertThat(complete(body("class Circle {} class com {} switch (s) { case Ci| }")).labels().filter { it.endsWith(" circle") }).isEmpty()
	}

	@Test
	fun `a pattern offered for a switch compiles there`() {
		assertThat(complete(body("Object circle = null, name = null; switch (s) { case Ci| }")).labels())
			.containsAtLeast("Circle circle1", "Circle(double radius, String name1)")
		val numbered = "sealed interface N permits R {} record R(int x, int x1) implements N {}\n" +
			"class Modern { void f(N n, int x) { switch (n) { case R| } } }"
		assertThat(complete(numbered).labels()).contains("R(int x2, int x1)")
		val generic =
			"sealed interface S<T> permits A, B, C, D {} final class A implements S<String> {} " +
				"final class B implements S<Integer> {} final class C<T> implements S<T> {} final class D<T> implements S<Integer> {}\n" +
				"class Modern { void f(S<String> s) { switch (s) { case | } } }"
		assertThat(complete(generic).labels().filter { it.endsWith(" a") || it.endsWith(" b") || it.endsWith(" c") })
			.containsExactly("A a", "C<?> c")
		assertThat(complete(generic).labels()).doesNotContain("D<?> d")
		val inner = { use: String -> "class Outer<T> { sealed interface S permits B, P {} final class B<U> implements S {} final class P implements S {} $use }\n" }
		val use = "void f(Outer.S s) { switch (s) { case | } }"
		for (code in listOf(inner(use), inner("") + "class Modern { $use }")) {
			assertWithMessage(code).that(complete(code).labels()).containsAtLeast("Outer.B b", "Outer.P p")
		}
		val hidden = "class Outer { sealed interface S permits Seen, Hidden {} record Seen() implements S {} private record Hidden() implements S {} }\n" +
			"class Modern { void f(Outer.S s) { switch (s) { case | } } }"
		assertThat(complete(hidden).labels()).contains("Outer.Seen seen")
		assertThat(complete(hidden).labels()).doesNotContain("Outer.Hidden hidden")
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
		assertThat(item.insertText).contains("return null;")
		assertThat(complete("record Modern(int abc) { equ| }", 17).first { it.ideLabel == "equals" }.insertText).contains("return false;")
		val own = "enum Modern { A { int value() { return 1; } }; abstract int value(); val| }"
		assertThat(complete(own, 17).filter { it.ideLabel == "value" }.map { it.insertText }.filter { "@Override" in it }).isEmpty()
		assertThat(complete("class Modern extends java.util.ArrayList<String> { ensureCap| }", 8).first().insertText).contains("@Override")
		assertThat(complete("interface Modern extends Runnable { ru| }", 8).map { it.insertText }.filter { "@Override" in it }).isEmpty()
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
		assertThat(complete("class Modern { int n = switch (0) { default -> { yie| } }; }", 17).labels()).contains("yield")
		assertThat(complete("class Modern { static { retu| } }", 17).labels()).contains("return")
		assertThat(complete(body("yie|"), 17).labels()).doesNotContain("yield")
		assertThat(complete(body("switch (s) { case Circle a whe| }")).labels()).contains("when")
		assertThat(complete(body("switch (s) { case Circle a /* why: -> */ whe| }")).labels()).contains("when")
		assertThat(complete(body("whe|")).labels()).doesNotContain("when")
	}

	@Test
	fun `preview features need the setting`() {
		val unnamed = "Runnable r = () -> { try { o.hashCode(); } catch (Exception _) { o.hash| } };"
		assertThat(complete(body(unnamed), preview = true).labels()).contains("hashCode")
		assertThat(complete("voi|", preview = true).labels()).contains("void")
		assertThat(complete("voi|", preview = false).labels()).doesNotContain("void")
		for (template in listOf("h.\"\\{o}\"", "h.\"text\"")) {
			assertWithMessage(template).that(complete(body("Object n = $template; o.hash|"), preview = true).labels()).contains("hashCode")
		}
		assertThat(complete(body("o.|\"text\";"), preview = true).labels()).contains("hashCode")
		assertThat(complete(body("o.|\"\\{c}\";"), preview = true).labels()).contains("hashCode")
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
