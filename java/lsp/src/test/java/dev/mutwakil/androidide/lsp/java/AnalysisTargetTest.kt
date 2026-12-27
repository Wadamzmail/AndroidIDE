package dev.mutwakil.androidide.lsp.java

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSelectedEvent
import dev.mutwakil.androidide.projects.FileManager
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Paths

@RunWith(RobolectricTestRunner::class)
class AnalysisTargetTest {
	private val source = Paths.get("/p/app/src/main/java/A.java")
	private val other = Paths.get("/p/app/src/main/java/B.java")
	private val stub = Paths.get("/p/app/.idea/completion/kotlin-stubs/a/C.java")
	private val server = JavaLanguageServer()

	@After
	fun closeDocuments() {
		listOf(source, other, stub).forEach { FileManager.onDocumentClose(DocumentCloseEvent(it)) }
	}

	private fun open(file: java.nio.file.Path) {
		val event = DocumentOpenEvent(file, "", 0)
		FileManager.onDocumentOpen(event)
		server.onFileOpened(event)
	}

	private fun close(file: java.nio.file.Path) {
		val event = DocumentCloseEvent(file)
		FileManager.onDocumentClose(event)
		server.onFileClosed(event)
	}

	@Test
	fun `closing the analysed file drops it even while a stub stays open`() {
		open(stub)
		open(source)
		server.onFileSelected(DocumentSelectedEvent(stub))
		assertThat(server.selectedFile).isEqualTo(source)

		close(source)

		assertThat(server.selectedFile).isNull()
	}

	@Test
	fun `closing another file keeps the analysed one`() {
		open(other)
		open(source)

		close(other)

		assertThat(server.selectedFile).isEqualTo(source)
	}
}
