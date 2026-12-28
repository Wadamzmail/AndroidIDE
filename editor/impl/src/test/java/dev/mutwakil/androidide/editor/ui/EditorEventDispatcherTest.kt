package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.projects.FileManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Paths
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class EditorEventDispatcherTest {
	/** Holds the dispatcher in the delivery of the first change. */
	class SlowSubscriber {
		val received = CountDownLatch(1)
		val resume = CountDownLatch(1)

		@Subscribe
		fun onChange(
			@Suppress("UNUSED_PARAMETER") event: DocumentChangeEvent,
		) {
			received.countDown()
			resume.await()
		}
	}

	private val file = Paths.get("/project/Main.kt")

	private fun change(
		text: String,
		version: Int,
	) = DocumentChangeEvent(file, text, text, version, ChangeType.NEW_TEXT, 0, Range.NONE)

	@Test
	fun `waits until the file manager has the last edit though the queue is slow`() {
		val controller = Robolectric.buildActivity(Activity::class.java).setup()
		val editor = IDEEditor(controller.get())
		val dispatcher = EditorEventDispatcher(editor)
		val subscriber = SlowSubscriber()
		EventBus.getDefault().register(subscriber)
		try {
			dispatcher.init(CoroutineScope(Dispatchers.Default))
			dispatcher.dispatch(change("old", 1))
			dispatcher.dispatch(change("new", 2))
			subscriber.received.await()

			runBlocking {
				// Runs until it suspends, so its marker is in the queue before the check.
				val waiting = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.awaitDispatched() }
				assertThat(waiting.isCompleted).isFalse()
				assertThat(FileManager.getDocumentContents(file)).isEqualTo("old")

				subscriber.resume.countDown()
				withTimeout(10_000) { waiting.await() }
				assertThat(FileManager.getDocumentContents(file)).isEqualTo("new")
			}
		} finally {
			subscriber.resume.countDown()
			EventBus.getDefault().unregister(subscriber)
			dispatcher.destroy()
			FileManager.onDocumentClose(DocumentCloseEvent(file))
			editor.release()
			controller.destroy()
		}
	}
}
