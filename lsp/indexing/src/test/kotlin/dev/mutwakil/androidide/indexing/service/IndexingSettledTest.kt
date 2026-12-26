package dev.mutwakil.androidide.indexing.service

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IndexingSettledTest {
	private val tracker = IndexingProgressTracker()

	private fun TestScope.waiter(await: suspend () -> Unit): Job = backgroundScope.launch { await() }.also { runCurrent() }

	@Test
	fun `a tracker with nothing requested is settled`() =
		runTest {
			assertThat(waiter(tracker::awaitSettled).isCompleted).isTrue()
		}

	@Test
	fun `a pass that has not submitted anything is waited for although the state is idle`() =
		runTest {
			val pass = tracker.openPass()
			val waiter = waiter(tracker::awaitSettled)
			assertThat(tracker.state.value).isEqualTo(IndexingState.Idle)
			assertThat(waiter.isCompleted).isFalse()
			pass.close()
			runCurrent()
			assertThat(waiter.isCompleted).isTrue()
		}

	@Test
	fun `jobs that outlive their pass are waited for`() =
		runTest {
			val job = Job()
			tracker.openPass().use { it.track("a.jar", job) }
			val waiter = waiter(tracker::awaitSettled)
			assertThat(waiter.isCompleted).isFalse()
			job.complete()
			runCurrent()
			assertThat(waiter.isCompleted).isTrue()
		}

	@Test
	fun `closing the session releases whoever waits`() =
		runTest {
			tracker.openPass().track("a.jar", Job())
			val waiter = waiter(tracker::awaitSettled)
			tracker.reset()
			runCurrent()
			assertThat(waiter.isCompleted).isTrue()
		}

	@Test
	fun `a sync is waited for from the moment it is reported`() =
		runTest {
			val initialized = CompletableDeferred<Unit>()
			val manager = IndexingServiceManager(CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
			manager.register(
				object : IndexingService {
					override val id = "test"
					override val providedKeys = emptyList<IndexKey<*>>()

					override suspend fun initialize(registry: IndexRegistry) = initialized.await()

					override fun close() = Unit
				},
			)
			manager.onProjectSynced()
			val waiter = waiter(manager::awaitIndexed)
			assertThat(waiter.isCompleted).isFalse()
			initialized.complete(Unit)
			runCurrent()
			assertThat(waiter.isCompleted).isTrue()
		}
}
