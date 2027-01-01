package dev.mutwakil.androidide.git

import dev.mutwakil.androidide.git.core.models.GitProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.slf4j.LoggerFactory

/** A git operation that is running. */
data class GitTask(
	val title: UiText,
	val progress: GitProgress? = null,
	/** Whether it can be stopped without leaving the repository halfway. */
	val isCancellable: Boolean = false,
)

data class ConsoleLine(
	val time: Long,
	val text: String,
	val kind: Kind,
) {
	enum class Kind { COMMAND, OUTPUT, ERROR }
}

/**
 * Runs the operations that change a repository, one after the other, off the main thread.
 *
 * They belong to the app and not to a screen, so that they go on when the user leaves the editor.
 */
class GitTaskRunner(
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
	private companion object {
		val log = LoggerFactory.getLogger(GitTaskRunner::class.java)
		const val MAX_CONSOLE_LINES = 500
	}

	private val mutex = Mutex()

	/** The job of the running operation, if it can be cancelled. */
	@Volatile
	private var cancellable: Job? = null

	private val _running = MutableStateFlow<GitTask?>(null)
	val running: StateFlow<GitTask?> = _running.asStateFlow()

	private val _console = MutableStateFlow<List<ConsoleLine>>(emptyList())

	/** What was done, as the git commands that do the same. */
	val console: StateFlow<List<ConsoleLine>> = _console.asStateFlow()

	/**
	 * Runs [block] when the operations before it are over. It must handle its own failures. An operation
	 * that waits is not shown.
	 */
	fun launch(
		title: UiText,
		command: String,
		isCancellable: Boolean = false,
		block: suspend (onProgress: (GitProgress) -> Unit) -> Unit,
	): Job {
		return enqueue {
			cancellable = currentCoroutineContext().job.takeIf { isCancellable }
			_running.value = GitTask(title, isCancellable = isCancellable)
			print(command, ConsoleLine.Kind.COMMAND)
			try {
				block { progress -> _running.update { it?.copy(progress = progress) } }
			} catch (e: CancellationException) {
				print("cancelled", ConsoleLine.Kind.ERROR)
				throw e
			} catch (e: Throwable) {
				log.error("Unhandled failure of {}", command, e)
				print(e.message ?: e.toString(), ConsoleLine.Kind.ERROR)
			} finally {
				cancellable = null
				_running.value = null
			}
		}
	}

	/** Runs [block] after the operations that were launched before, without showing it. */
	fun afterAll(block: suspend () -> Unit) {
		enqueue { runCatching { block() }.onFailure { log.error("Failed to finish", it) } }
	}

	/** The caller itself waits in the line of [mutex], which is first come, first served, and only then is another thread used. */
	private fun enqueue(block: suspend () -> Unit): Job =
		scope.launch(start = CoroutineStart.UNDISPATCHED) {
			mutex.withLock {
				yield()
				block()
			}
		}

	/** Stops the running operation, if it can be. */
	fun cancel() {
		cancellable?.cancel()
	}

	fun print(
		text: String,
		kind: ConsoleLine.Kind = ConsoleLine.Kind.OUTPUT,
	) {
		if (text.isBlank()) return
		_console.update { (it + ConsoleLine(System.currentTimeMillis(), text, kind)).takeLast(MAX_CONSOLE_LINES) }
	}

	fun clearConsole() {
		_console.value = emptyList()
	}
}
