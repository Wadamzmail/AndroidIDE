/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.lsp.java.actions

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.java.JavaCompilerProvider
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.java.actions.diagnostics.AddImportAction
import dev.mutwakil.androidide.lsp.java.actions.diagnostics.AutoFixImportsAction
import dev.mutwakil.androidide.lsp.java.actions.diagnostics.AutoFixImportsAction.Result
import dev.mutwakil.androidide.lsp.java.actions.diagnostics.ImportCandidates
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import jdkx.tools.Diagnostic
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** @author Akash Yadav */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.DEFAULT_VALUE_STRING)
class AddImportTest {
	@Before
	fun setup() {
		JavaLSPTest.setup()
	}

	@Test
	fun addImport() {
		JavaLSPTest.apply {
			openFile("actions/AddImportAction")
			val diagnostic = unresolvedLocationDiagnostic()

			val file = this.file!!.toFile()
			val data = createActionData(diagnostic, file, this.file!!, this.server)

			val action = AddImportAction()
			action.prepare(data)
			assertThat(action.visible).isTrue()
			assertThat(action.enabled).isTrue()

			val execResult = runBlocking { action.execAction(data) }
			assertThat(execResult).isInstanceOf(ImportCandidates.Found::class.java)

			val result = execResult as ImportCandidates.Found
			assertThat(result.titles).contains("java.util.stream.Stream")
		}
	}
	
    @Test
	fun `autofix add import`() {
		JavaLSPTest.apply {
			openFile("actions/AddImportAction")
			val diagnostic = unresolvedLocationDiagnostic()

			val file = this.file!!.toFile()
			val data = createActionData(diagnostic, file, this.file!!, this.server)

			val action = AutoFixImportsAction()
			action.prepare(data)
			assertThat(action.visible).isTrue()
			assertThat(action.enabled).isTrue()

			val result = runBlocking { action.execAction(data) }

			assertThat(result).isInstanceOf(Result::class.java)

			val imports = (result as Result).fileImports
			val classes = result.classes

			assertThat(classes).isNotEmpty()
			assertThat(classes).containsKey("Stream")
			assertThat(classes["Stream"]).contains("java.util.stream.Stream")

			assertThat(imports).doesNotContain("java.util.stream.Stream")
		}
	}

	@Test
	fun `execAction returns None when nothing is importable`() {
		JavaLSPTest.apply {
			openFile("actions/AddImportActionNone")
			val diagnostic = unresolvedLocationDiagnostic()

			val file = this.file!!.toFile()
			val data = createActionData(diagnostic, file, this.file!!, this.server)

			val action = AddImportAction()
			action.prepare(data)
			assertThat(action.visible).isTrue()

			val execResult = runBlocking { action.execAction(data) }
			assertThat(execResult).isInstanceOf(ImportCandidates.None::class.java)
			assertThat((execResult as ImportCandidates.None).simpleName).isEqualTo("NoSuchClassAnywhere")
		}
	}

	@Test
	fun `prepare hides the action for a Java file in no module`() {
		JavaLSPTest.apply {
			openFile("actions/AddImportAction")
			val diagnostic = unresolvedLocationDiagnostic()

			val outside = java.io.File("/outside-any-project/Outside.java")
			val data = createActionData(diagnostic, outside, outside.toPath(), this.server)

			val action = AddImportAction()
			action.prepare(data)

			assertThat(action.visible).isFalse()
		}
	}

	@Test
	fun `prepare does not touch the compiler provider`() {
		JavaLSPTest.apply {
			openFile("actions/AddImportAction")
			val diagnostic = unresolvedLocationDiagnostic()

			val file = this.file!!.toFile()
			val data = createActionData(diagnostic, file, this.file!!, this.server)

			// A call to the compiler provider from prepare() would be main-thread SQLite I/O once the
			// index backs class lookups, so record every call to it and assert none happened.
			mockkStatic(JavaCompilerProvider::class)
			try {
				val action = AddImportAction()
				action.prepare(data)

				assertThat(action.visible).isTrue()
				assertThat(action.enabled).isTrue()
				verify(exactly = 0) { JavaCompilerProvider.get(any()) }
			} finally {
				unmockkStatic(JavaCompilerProvider::class)
			}
		}
	}

	private fun unresolvedLocationDiagnostic() =
		runBlocking {
			val file = checkNotNull(JavaLSPTest.file)
			val diagnosticItem =
				checkNotNull(
					JavaLSPTest.server.analyze(file).diagnostics.firstOrNull {
						it.code == "compiler.err.cant.resolve.location"
					},
				) { "no unresolved-location diagnostic found in $file" }

			val diagnostic =
				checkNotNull(
					JavaLSPTest.getCompiler().compile(file).run { task ->
						task.diagnostics.firstOrNull { diagnostic ->
							val source = diagnostic.source ?: return@firstOrNull false
							if (diagnostic.code != "compiler.err.cant.resolve.location" ||
								source.toUri() != file.toUri()
							) {
								return@firstOrNull false
							}

							val content =
								try {
									source.getCharContent(true)
								} catch (_: Exception) {
									return@firstOrNull false
								}
							val start = diagnostic.startPosition
							val end = diagnostic.endPosition

							start >= 0 && end >= start && end <= content.length
						}
					},
				) { "no valid unresolved-location compiler diagnostic found in $file" }

			diagnosticItem.copy(extra = diagnostic)
		}

}
