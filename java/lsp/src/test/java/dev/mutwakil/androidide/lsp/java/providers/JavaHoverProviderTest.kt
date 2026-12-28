package dev.mutwakil.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.java.JavaCompilerProvider
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.lsp.models.SectionKind
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySource
import dev.mutwakil.androidide.projects.util.findAppModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class JavaHoverProviderTest {
	@Before
	fun setUp() = JavaLSPTest.setup()

	/** The hover at the `|` of [members], the body of a class `Hovered`. */
	private fun hover(
		members: String,
		librarySources: (File, String, String) -> Sequence<LibrarySource> = { _, _, _ -> emptySequence() },
	): Hover? {
		val app = findAppModule()!!
		val sibling = app.compileJavaSourceClasses.allSources().map { it.file }.first { it.startsWith(app.projectDirPath) }
		val file = sibling.resolveSibling("Hovered.java").toFile()
		val marked = "package com.itsaky.test.app;\nimport java.io.IOException;\nclass Hovered {\n$members\n}"
		val offset = marked.indexOf('|').also { check(it >= 0) }
		val before = marked.substring(0, offset)
		file.writeText(marked.removeRange(offset, offset + 1))
		return try {
			app.compileJavaSourceClasses.append(file.toPath(), sibling.parent.parent.parent.parent.parent)
			val position = Position(before.count { it == '\n' }, before.length - before.lastIndexOf('\n') - 1)
			JavaHoverProvider(JavaCompilerProvider.get(app), ICancelChecker.NOOP, librarySources)
				.hover(HoverParams(file.toPath(), position, ICancelChecker.NOOP))
		} finally {
			file.delete()
		}
	}

	@Test
	fun `a method shows its signature, documentation and class`() {
		val hover =
			hover(
				"""
				/**
				 * Reads <b>all</b>.
				 * @param size how many
				 * @return the {@code int}
				 */
				protected static <T extends Number> java.util.List<T> read(int size, String... names) throws IOException { return null; }
				static void f() throws IOException { re|ad(1); }
				""".trimIndent(),
			)!!

		assertThat(hover.signature).isEqualTo(
			"protected static <T extends Number> List<T> read(\n    int size,\n    String... names\n)\nthrows IOException",
		)
		assertThat(hover.language).isEqualTo("java")
		assertThat(hover.container).isEqualTo("com.itsaky.test.app.Hovered")
		assertThat(hover.documentation.description).isEqualTo("Reads **all**.")
		assertThat(hover.documentation.sections.map { it.kind to it.entries })
			.containsExactly(
				SectionKind.PARAMETERS to listOf("`size` – how many"),
				SectionKind.RETURNS to listOf("the `int`"),
			).inOrder()
	}

	@Test
	fun `types, fields and variables`() {
		assertThat(hover("static abstract class |A<T> extends Thread implements Runnable {}")!!.signature)
			.isEqualTo("abstract static class A<T>\nextends Thread\nimplements Runnable")
		assertThat(hover("/** Most. */ public static final int |MAX = 5;")!!.signature).isEqualTo("public static final int MAX = 5")
		assertThat(hover("/** Most. */ private int max; int f() { return m|ax; }")!!.documentation.description).isEqualTo("Most.")
		assertThat(hover("void f() { String text = null; text.trim(); te|xt = null; }")!!.signature).isEqualTo("String text")
		assertThat(hover("/** @param age in years */ int f(int age) { return a|ge; }")!!.documentation.description).isEqualTo("in years")
	}

	@Test
	fun `an override without a comment takes the overridden one`() {
		val hover = hover("interface A { /** Runs. */ void run(); }\nclass B implements A { public void ru|n() {} }")!!

		assertThat(hover.documentation.description).isEqualTo("Runs.")
	}

	@Test
	fun `a comment that only inherits is passed over`() {
		val hover =
			hover(
				"interface A { /** Runs. */ void run(); }\nstatic class B implements A { /** {@inheritDoc} */ public void run() {} }\n" +
					"static class C extends B { public void ru|n() {} }",
			)!!

		assertThat(hover.documentation.description).isEqualTo("Runs.")
	}

	@Test
	fun `constants are written as Java literals`() {
		assertThat(hover("static final String |NL = \"\\n\\\"\\\\\";")!!.signature).isEqualTo("static final String NL = \"\\n\\\"\\\\\"")
		assertThat(hover("static final char |Q = '\\'';")!!.signature).isEqualTo("static final char Q = '\\''")
	}

	@Test
	fun `overloads whose classes have the same name are told apart`() {
		val members = "/** Util. */ void f(java.util.Date d) {}\n/** Sql. */ void f(java.sql.Date d) {}\n"

		assertThat(hover(members + "void g(java.sql.Date d) { |f(d); }")!!.documentation.description).isEqualTo("Sql.")
		assertThat(hover(members + "void g(java.util.Date d) { |f(d); }")!!.documentation.description).isEqualTo("Util.")
	}

	@Test
	fun `a library method is documented from its sources`() {
		val asked = mutableListOf<String>()
		val hover =
			hover("Object f(StringBuilder b) { return b.app|end(1); }") { jar, classFile, name ->
				asked += "${jar.name} $classFile $name"
				sequenceOf(
					LibrarySource(
						"StringBuilder.java",
						"package java.lang;\npublic final class StringBuilder {\n/** An int. */ public StringBuilder append(int i) {}\n" +
							"/** Text. */ public StringBuilder append(String s) {}\n}",
					),
				)
			}!!

		assertThat(hover.documentation.description).isEqualTo("An int.")
		assertThat(asked.first()).isEqualTo("android.jar java/lang/StringBuilder.class append")
	}

	@Test
	fun `a name that does not resolve has no hover`() {
		assertThat(hover("void f() { miss|ing(); }")).isNull()
	}
}
