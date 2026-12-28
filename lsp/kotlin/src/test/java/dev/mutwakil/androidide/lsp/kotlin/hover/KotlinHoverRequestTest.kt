package dev.mutwakil.androidide.lsp.kotlin.hover

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPreemptedException
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.FileManager
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
			// Asked once per attempt before the file is read, and again after waiting for a newer one.
			val hasRetried = CountDownLatch(2)
			val checker =
				object : ICancelChecker.Default() {
					override fun abortIfCancelled() {
						hasRetried.countDown()
						super.abortIfCancelled()
					}
				}
			val params = HoverParams(path, Position(0, 0, offset), checker)
			val hover =
				runBlocking {
					lateinit var request: Deferred<Hover?>
					env.ktSymbolIndex.withLiveKtFileAsync(path) { live ->
						FileManager.onDocumentContentChange(DocumentChangeEvent(path, edited, edited, 2, ChangeType.NEW_TEXT, 0, Range.NONE))
						check(live.isStale)
						request = async(Dispatchers.Default) { context(env) { findHoverAt(params) } }
						assertThat(hasRetried.await(30, TimeUnit.SECONDS)).isTrue()
					}
					request.await()
				}

			assertThat(hover?.signature).isEqualTo("fun old()")
		} finally {
			FileManager.onDocumentClose(DocumentCloseEvent(path))
		}
	}

	@Test
	fun `a cancelled request throws`() {
		val params = paramsWith(ICancelChecker.CANCELLED)

		assertThrows(CancellationException::class.java) { runBlocking { context(env) { findHoverAt(params) } } }
	}

	@Test
	fun `a cancelled coroutine throws while it waits for the file`() {
		val original = "package p\nfun old() {}"
		val edited = "package p\n\nfun old() {}"
		createSourceFile("StaleCancelled.kt", original)
		val path = env.sourceRoots.first().resolve("StaleCancelled.kt")
		FileManager.onDocumentOpen(DocumentOpenEvent(path, original, 1))
		try {
			lateinit var request: Job
			// Cancels the coroutine and stays active itself; asked just before the file is found outdated.
			val checker =
				object : ICancelChecker.Default() {
					override fun abortIfCancelled() = request.cancel()
				}
			val params = HoverParams(path, Position(0, 0, edited.indexOf("old")), checker)
			var thrown: Throwable? = null
			runBlocking {
				env.ktSymbolIndex.withLiveKtFileAsync(path) { live ->
					FileManager.onDocumentContentChange(DocumentChangeEvent(path, edited, edited, 2, ChangeType.NEW_TEXT, 0, Range.NONE))
					check(live.isStale)
					request =
						launch(Dispatchers.Default, CoroutineStart.LAZY) {
							thrown = runCatching { context(env) { findHoverAt(params) } }.exceptionOrNull()
						}
					runBlocking { request.join() }
				}
			}

			assertThat(checker.isCancelled()).isFalse()
			assertThat(thrown).isInstanceOf(CancellationException::class.java)
		} finally {
			FileManager.onDocumentClose(DocumentCloseEvent(path))
		}
	}

	@Test
	fun `a request that keeps being preempted has no answer`() {
		val preempted =
			object : ICancelChecker.Default() {
				var count = 0

				override fun abortIfCancelled() {
					if (count++ < 2) throw AnalysisPreemptedException()
				}
			}

		val hover = runBlocking { context(env) { findHoverAt(paramsWith(preempted)) } }

		assertThat(hover).isNull()
		assertThat(preempted.count).isAtLeast(2)
	}

	private fun paramsWith(checker: ICancelChecker): HoverParams {
		val text = "package p\nfun old() {}"
		createSourceFile("Cancelled.kt", text)
		return HoverParams(env.sourceRoots.first().resolve("Cancelled.kt"), Position(0, 0, text.indexOf("old")), checker)
	}
}
