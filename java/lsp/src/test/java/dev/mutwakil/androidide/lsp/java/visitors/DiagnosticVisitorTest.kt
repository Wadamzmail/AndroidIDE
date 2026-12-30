package dev.mutwakil.androidide.lsp.java.visitors

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.compiler.JavaLanguageLevel
import dev.mutwakil.androidide.lsp.java.compiler.SourceFileObject
import dev.mutwakil.androidide.lsp.java.models.CompilationRequest
import dev.mutwakil.androidide.projects.util.findAppModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class DiagnosticVisitorTest {
	@Before
	fun setUp() = JavaLSPTest.setup()

	private fun unused(code: String): List<String> {
		val app = findAppModule()!!
		val sibling = app.compileJavaSourceClasses.allSources().map { it.file }.first { it.startsWith(app.projectDirPath) }
		val file = sibling.resolveSibling("Unused.java")
		file.toFile().writeText(code)
		val compiler =
			object : JavaCompilerService(app) {
				override fun getLanguageLevel() = JavaLanguageLevel(21, true)
			}
		return try {
			val source = SourceFileObject(file, code, Instant.now())
			compiler.compile(CompilationRequest(listOf(source))).get { task ->
				DiagnosticVisitor(task.task).run {
					scan(task.root(), mutableMapOf())
					notUsed().map { it.simpleName.toString() }
				}
			}
		} finally {
			compiler.close()
			file.toFile().delete()
		}
	}

	@Test
	fun `record components and unnamed variables are not reported as unused`() {
		val code =
			"""
			package com.itsaky.test.app;
			record Unused(int component, String... rest) {
				Unused { try { } catch (RuntimeException caught) { } }
				private static int field;
				void f() { int local = 1; try { } catch (RuntimeException _) { } }
				enum E { A; private int inEnum; }
				private static final String KEY = "k";
				@java.lang.annotation.Target(java.lang.annotation.ElementType.FIELD) @interface Name { String value(); }
				record Named(@Name(KEY) int n) { }
			}
			""".trimIndent()

		assertThat(unused(code)).containsExactly("field", "inEnum", "local", "caught")
	}
}
