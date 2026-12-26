package dev.mutwakil.androidide.completion.kotlin

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.completion.kotlin.KotlinStubGenerationQueue.Priority.BACKGROUND
import dev.mutwakil.androidide.completion.kotlin.KotlinStubGenerationQueue.Priority.USER
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

class KotlinStubGenerationQueueTest {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private val log = ArrayList<String>()
	private val flushes = Channel<Unit>(Channel.UNLIMITED)

	private val ready = MutableStateFlow(true)

	/** What generating a file does; by default it succeeds. */
	private val behaviour = HashMap<String, suspend (() -> Boolean) -> StubOutcome>()

	private val work =
		object : KotlinStubWork {
			override suspend fun generate(
				source: File,
				isSuperseded: () -> Boolean,
			): StubOutcome {
				synchronized(log) { log += "+${source.name}" }
				return behaviour[source.name]?.invoke(isSuperseded) ?: StubOutcome.DONE
			}

			override suspend fun remove(source: File) {
				synchronized(log) { log += "-${source.name}" }
			}

			override suspend fun flush() {
				flushes.send(Unit)
			}

			override suspend fun awaitReady() {
				ready.first { it }
			}
		}

	private val queue = KotlinStubGenerationQueue(scope, work, retryDelay = 1.milliseconds, flushInterval = 1.hours)

	@After
	fun tearDown() = scope.cancel()

	private fun files(vararg names: String) = names.map(::File).toSet()

	private suspend fun awaitFlush() = withTimeout(5_000) { flushes.receive() }

	/** Holds the worker inside "gate" until the returned function is called. */
	private suspend fun holdWorker(): () -> Unit {
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		behaviour["gate"] = {
			entered.complete(Unit)
			release.await()
			StubOutcome.DONE
		}
		queue.submit(StubBatch(generate = files("gate")), USER)
		withTimeout(5_000) { entered.await() }
		log.clear()
		return { release.complete(Unit) }
	}

	@Test
	fun `a batch is flushed once`() =
		runBlocking<Unit> {
			queue.submit(StubBatch(generate = files("a", "b", "c")), USER)
			awaitFlush()
			assertThat(log).containsExactly("+a", "+b", "+c").inOrder()
			assertThat(flushes.tryReceive().isSuccess).isFalse()
			assertThat(queue.progress.value.isActive).isFalse()
		}

	@Test
	fun `repeated saves of a waiting file run once`() =
		runBlocking<Unit> {
			val release = holdWorker()
			repeat(10) { queue.submit(StubBatch(generate = files("a")), USER) }
			release()
			awaitFlush()
			assertThat(log).containsExactly("+a")
		}

	@Test
	fun `the newest request for a file wins`() =
		runBlocking<Unit> {
			val release = holdWorker()
			queue.submit(StubBatch(generate = files("deleted")), USER)
			queue.submit(StubBatch(remove = files("deleted")), USER)
			queue.submit(StubBatch(remove = files("recreated")), USER)
			queue.submit(StubBatch(generate = files("recreated")), USER)
			release()
			awaitFlush()
			assertThat(log).containsExactly("-deleted", "+recreated")
		}

	@Test
	fun `a save runs before a scan that is already waiting`() =
		runBlocking<Unit> {
			val release = holdWorker()
			queue.submit(StubBatch(generate = files("x", "saved", "y")), BACKGROUND)
			queue.submit(StubBatch(generate = files("saved")), USER)
			queue.submit(StubBatch(generate = files("saved")), BACKGROUND)
			release()
			awaitFlush()
			assertThat(log).containsExactly("+saved", "+x", "+y").inOrder()
		}

	@Test
	fun `a running generation learns that it was superseded`() =
		runBlocking<Unit> {
			val seen = ArrayList<Boolean>()
			behaviour["a"] = { isSuperseded ->
				if (seen.isEmpty()) {
					seen += isSuperseded()
					queue.submit(StubBatch(generate = files("a")), USER)
				}
				seen += isSuperseded()
				StubOutcome.DONE
			}
			queue.submit(StubBatch(generate = files("a")), USER)
			awaitFlush()
			assertThat(seen).containsExactly(false, true, false).inOrder()
		}

	@Test
	fun `errors and preemption do not stop the worker`() =
		runBlocking<Unit> {
			behaviour["error"] = { throw StackOverflowError() }
			behaviour["preempted"] = { throw CancellationException("preempted") }
			queue.submit(StubBatch(generate = files("error", "preempted", "ok")), USER)
			awaitFlush()
			assertThat(log).contains("+ok")
			queue.submit(StubBatch(generate = files("later")), USER)
			awaitFlush()
			assertThat(log).contains("+later")
		}

	@Test
	fun `a file that is not ready is retried`() =
		runBlocking<Unit> {
			var attempts = 0
			val done = CompletableDeferred<Unit>()
			behaviour["a"] = {
				if (++attempts < 4) StubOutcome.RETRY else StubOutcome.DONE.also { done.complete(Unit) }
			}
			queue.submit(StubBatch(generate = files("a")), USER)
			withTimeout(5_000) { done.await() }
			assertThat(attempts).isEqualTo(4)
		}

	@Test
	fun `nothing runs or shows as running until the project is ready`() =
		runBlocking<Unit> {
			ready.value = false
			queue.submit(StubBatch(generate = files("a")), USER)
			delay(100)
			assertThat(log).isEmpty()
			assertThat(queue.progress.value.isActive).isFalse()
			ready.value = true
			awaitFlush()
			assertThat(log).containsExactly("+a")
		}

	@Test
	fun `a run pauses when the project stops being ready`() =
		runBlocking<Unit> {
			val release = holdWorker()
			queue.submit(StubBatch(generate = files("a")), BACKGROUND)
			ready.value = false
			release()
			delay(100)
			assertThat(log).isEmpty()
			ready.value = true
			awaitFlush()
			assertThat(log).containsExactly("+a")
		}

	@Test
	fun `progress counts the whole run`() =
		runBlocking<Unit> {
			val release = holdWorker()
			queue.submit(StubBatch(generate = files("a", "b")), BACKGROUND)
			var seen: KotlinStubProgress? = null
			behaviour["b"] = {
				seen = queue.progress.value
				StubOutcome.DONE
			}
			release()
			awaitFlush()
			assertThat(seen).isEqualTo(KotlinStubProgress(File("b"), completed = 2, total = 3))
		}
}
