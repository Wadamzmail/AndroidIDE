package dev.mutwakil.androidide.lsp.kotlin.hover

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.FileManager
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test

internal class KotlinHoverRequestTest : KtLspTest() {
	override val enableParserEventSystem = true

	@Test
	fun `waits for the text the caret is in`() {
		val original = "package p\nfun old() {}\nfun other() {}"
		val edited = "package p\nfun added() {}\nfun old() {}\nfun other() {}"
		createSourceFile("Stale.kt", original)
		val path = env.sourceRoots.first().resolve("Stale.kt")
		FileManager.onDocumentOpen(DocumentOpenEvent(path, original, 1))
		try {
			// In the text from before the edit, `other` is at this offset.
			val offset = edited.indexOf("old")
			val params = HoverParams(path, Position(0, 0, offset), ICancelChecker.NOOP)
			val hover =
				runBlocking {
					lateinit var request: Deferred<Hover?>
					env.ktSymbolIndex.withLiveKtFileAsync(path) { live ->
						FileManager.onDocumentContentChange(DocumentChangeEvent(path, edited, edited, 2, ChangeType.NEW_TEXT, 0, Range.NONE))
						check(live.isStale)
						request = async(Dispatchers.Default) { context(env) { findHoverAt(params) } }
						Thread.sleep(300)
					}
					request.await()
				}

			assertThat(hover?.signature).isEqualTo("fun old()")
		} finally {
			FileManager.onDocumentClose(DocumentCloseEvent(path))
		}
	}
}
