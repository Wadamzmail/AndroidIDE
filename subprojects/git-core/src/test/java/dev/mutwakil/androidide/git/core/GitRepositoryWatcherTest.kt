package dev.mutwakil.androidide.git.core

import android.os.FileObserver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class GitRepositoryWatcherTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Test
	fun `a Git event burst triggers only one refresh after the last event settles`() = runTest {
		var refreshes = 0
		GitRepositoryWatcher(
			gitDir = temporaryFolder.root.resolve("missing-git-dir"),
			scope = backgroundScope,
			debounceDelay = 100.milliseconds,
			context = StandardTestDispatcher(testScheduler),
		) { refreshes++ }.use { watcher ->
			watcher.start()
			runCurrent()
			watcher.handleFileEvent(FileObserver.MODIFY, "index")
			advanceTimeBy(60)
			watcher.handleFileEvent(FileObserver.MOVED_TO, "HEAD")
			advanceTimeBy(99)
			assertEquals(0, refreshes)
			advanceTimeBy(1)
			runCurrent()
			assertEquals(1, refreshes)
		}
	}

	@Test
	fun `ignores paused and irrelevant events and cancels a pending refresh on stop`() = runTest {
		var refreshes = 0
		GitRepositoryWatcher(
			gitDir = temporaryFolder.root.resolve("missing-git-dir"),
			scope = backgroundScope,
			debounceDelay = 100.milliseconds,
			context = StandardTestDispatcher(testScheduler),
		) { refreshes++ }.use { watcher ->
			watcher.start()
			runCurrent()
			watcher.handleFileEvent(FileObserver.ACCESS, "index")
			watcher.handleFileEvent(FileObserver.MODIFY, null)
			watcher.pause()
			watcher.notifyChanged()
			watcher.resume()
			advanceTimeBy(101)
			assertEquals(0, refreshes)

			watcher.notifyChanged()
			runCurrent()
			watcher.stop()
			advanceTimeBy(101)
			assertEquals(0, refreshes)

			watcher.start()
			runCurrent()
			watcher.notifyChanged()
			advanceTimeBy(101)
			assertEquals(1, refreshes)
		}
	}
}
