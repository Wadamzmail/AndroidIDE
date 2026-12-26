package dev.mutwakil.androidide.lsp.java.compiler

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.lsp.java.JavaLSPTest
import dev.mutwakil.androidide.lsp.java.models.CompilationRequest
import dev.mutwakil.androidide.lsp.java.models.DiagnosticCode
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.projects.FileManager
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class UnresolvedNameDiagnosticsTest {
	private val file get() = JavaLSPTest.file!!

	@Before
	fun setup() {
		JavaLSPTest.setup()
		JavaLSPTest.openFile("completion/MembersCompletionTest")
	}

	@Test
	fun `an unresolved name in an unfinished lambda is reported with its range`() {
		// javac reports the names in the lambda from a copy of the tree, which has no end positions.
		val source = "class A { First first; void m() { t(k -> { new Second; int i = "

		val names = mutableListOf<String>()
		JavaLSPTest.getCompiler().compile(listOf(SourceFileObject(file, source, Instant.now()))).run { task ->
			task.diagnostics
				.filter { it.code == DiagnosticCode.NOT_IMPORTED.id }
				.mapTo(names) { source.substring(it.startPosition.toInt(), maxOf(it.startPosition, it.endPosition).toInt()) }
		}

		assertThat(names).containsExactly("First", "Second")
	}

	@Test
	fun `an edit during a compile makes the next request recompile`() {
		val compiler = JavaLSPTest.getCompiler()
		compiler.invalidateCompile()
		val edited = "class Edited { Unknown field; }"
		val editWhileCompiling =
			CompilationTaskProcessor { task, onUnit ->
				DefaultCompilationTaskProcessor().process(task, onUnit)
				Thread.sleep(5)
				edit(edited)
			}
		compiler
			.compile(CompilationRequest(listOf(SourceFileObject(file)), compilationTaskProcessor = editWhileCompiling))
			.run { }

		var compiled = ""
		compiler.compile(file).run { compiled = it.root(file).toString() }

		assertThat(compiled).contains("class Edited")
	}

	private fun edit(text: String) =
		FileManager.onDocumentContentChange(
			DocumentChangeEvent(file, text, text, Int.MAX_VALUE, ChangeType.NEW_TEXT, 0, Range.NONE),
		)
}
