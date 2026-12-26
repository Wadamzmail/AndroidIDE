package dev.mutwakil.androidide.completion.kotlin

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KotlinStubServiceTest {
	private val idle = KotlinStubProgress()
	private val source = MutableStateFlow(idle)
	private val session = MutableStateFlow<Flow<KotlinStubProgress>?>(source)
	private val shown = ArrayList<KotlinStubProgress>()

	private fun TestScope.collect() {
		backgroundScope.launch { KotlinStubService.progressOf(session).collect { shown += it } }
		runCurrent()
	}

	@Test
	fun `a short run is not shown`() =
		runTest {
			collect()
			source.value = KotlinStubProgress(total = 1)
			advanceTimeBy(400)
			source.value = idle
			advanceTimeBy(1_000)
			assertThat(shown).containsExactly(idle)
		}

	@Test
	fun `a long run is shown until it ends`() =
		runTest {
			collect()
			source.value = KotlinStubProgress(total = 9)
			advanceTimeBy(300)
			source.value = KotlinStubProgress(completed = 4, total = 9)
			advanceTimeBy(300)
			source.value = KotlinStubProgress(completed = 5, total = 9)
			runCurrent()
			source.value = idle
			runCurrent()
			assertThat(shown.map { it.completed to it.total }).containsExactly(0 to 0, 4 to 9, 5 to 9, 0 to 0).inOrder()
		}

	@Test
	fun `closing the project ends what is shown`() =
		runTest {
			collect()
			source.value = KotlinStubProgress(total = 9)
			advanceTimeBy(600)
			assertThat(shown.last().isActive).isTrue()
			session.value = null
			runCurrent()
			assertThat(shown.last()).isEqualTo(idle)
		}
}
