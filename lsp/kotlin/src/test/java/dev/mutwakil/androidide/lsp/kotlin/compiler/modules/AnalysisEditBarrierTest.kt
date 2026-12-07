package dev.mutwakil.androidide.lsp.kotlin.compiler.modules

import dev.mutwakil.androidide.progress.ICancelChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS

class AnalysisEditBarrierTest {
	@Test
	fun `nested barriers reject all priority levels and unwind after an exception`() {
		val failure = IllegalStateException("edit failed")
		val thrown = assertThrows(IllegalStateException::class.java) {
			AnalysisScheduler.preemptingAnalysis {
				AnalysisScheduler.preemptingAnalysis {
					for (priority in AnalysisPriority.entries) {
						assertThrows(AnalysisPreemptedException::class.java) { analyze(priority) }
					}
				}
				assertThrows(AnalysisPreemptedException::class.java) { analyze(AnalysisPriority.INTERACTIVE) }
				throw failure
			}
		}
		assertSame(failure, thrown)
		assertEquals("analyzed", analyze(AnalysisPriority.INTERACTIVE))
	}

	@Test
	fun `an interactive holder is preempted while an edit barrier is raised`() {
		val holderReady = CountDownLatch(1)
		val holderPreempted = CountDownLatch(1)
		val executor = Executors.newSingleThreadExecutor()
		val checker = ScheduledCancelChecker(ICancelChecker.NOOP)
		try {
			val holder = executor.submit {
				AnalysisScheduler.withLock(AnalysisPriority.INTERACTIVE, checker, {
					checker.preempt()
					holderPreempted.countDown()
				}) {
					holderReady.countDown()
					assertTrue(holderPreempted.await(3, SECONDS))
					assertThrows(AnalysisPreemptedException::class.java) { checker.abortIfCancelled() }
				}
			}
			assertTrue(holderReady.await(3, SECONDS))
			AnalysisScheduler.preemptingAnalysis { holder.get(3, SECONDS) }
			assertEquals("analyzed", analyze(AnalysisPriority.INTERACTIVE))
		} finally {
			holderPreempted.countDown()
			executor.shutdownNow()
		}
	}

	@Test
	fun `retry waits for an edit barrier to end before trying analysis again`() {
		val barrierRaised = CountDownLatch(1)
		val retryWaiting = CountDownLatch(1)
		val executor = Executors.newSingleThreadExecutor()
		val checker = object : ICancelChecker by ICancelChecker.NOOP {
			override fun abortIfCancelled() {
				retryWaiting.countDown()
			}
		}
		try {
			val edit = executor.submit {
				AnalysisScheduler.preemptingAnalysis {
					barrierRaised.countDown()
					assertTrue("retry did not wait for the edit", retryWaiting.await(3, SECONDS))
				}
			}
			assertTrue(barrierRaised.await(3, SECONDS))
			var attempts = 0
			val result = retryingOnPreemption(checker, "test edit barrier") {
				attempts++
				analyze(AnalysisPriority.INTERACTIVE)
			}

			assertEquals("analyzed", result)
			assertEquals(2, attempts)
			edit.get(3, SECONDS)
		} finally {
			retryWaiting.countDown()
			executor.shutdownNow()
		}
	}

	private fun analyze(priority: AnalysisPriority): String =
		AnalysisScheduler.withLock(priority, ICancelChecker.NOOP, {}) { "analyzed" }
}
