/*
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package dev.mutwakil.androidide.completion.kotlin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * How far the queue is through the work it was given.
 *
 * @property current The file being generated, or null between files.
 * @property completed Files finished since the queue was last idle.
 * @property total [completed] plus the files still to do; 0 when idle.
 */
data class KotlinStubProgress(
	val current: File? = null,
	val completed: Int = 0,
	val total: Int = 0,
) {
	val isActive: Boolean
		get() = total > 0
}

/**
 * The files of one save, delete or project scan. A file in both sets is generated.
 */
data class StubBatch(
	val generate: Set<File> = emptySet(),
	val remove: Set<File> = emptySet(),
)

/** What to do with a file once it was processed. */
enum class StubOutcome { DONE, RETRY }

/** The work the queue runs, one call at a time. */
interface KotlinStubWork {
	/**
	 * Generates and stores the stubs of [source]. [isSuperseded] tells whether a newer request for the
	 * file has arrived, in which case the result must not be stored.
	 */
	suspend fun generate(
		source: File,
		isSuperseded: () -> Boolean,
	): StubOutcome

	/** Deletes the stubs of [source]. */
	suspend fun remove(source: File)

	/** Runs whenever the queue empties, and now and then during a long run. */
	suspend fun flush()

	/** Waits until files may be processed. Runs before each one, so work can also pause half way. */
	suspend fun awaitReady()
}

/**
 * Runs stub generation for the whole project, one file at a time.
 *
 * There is one queue rather than one per module because Kotlin analysis is serialized process-wide
 * anyway: more workers would only block more threads on the same lock, and one queue lets a save jump
 * ahead of a project scan and keeps a save-all atomic across modules.
 *
 * A batch becomes visible to the worker all at once. Requests are keyed by file, so saving a file ten
 * times before the worker reaches it costs one generation, and the newest request always wins.
 */
class KotlinStubGenerationQueue(
	private val scope: CoroutineScope,
	private val work: KotlinStubWork,
	private val retryDelay: Duration = 250.milliseconds,
	private val flushInterval: Duration = 3.seconds,
) {
	enum class Priority { USER, BACKGROUND }

	private enum class Operation { GENERATE, REMOVE }

	private class Request(
		val file: File,
		val operation: Operation,
		val priority: Priority,
		val attempt: Int = 0,
	)

	private val lock = Any()

	// Guarded by lock. A file is in at most one of the two.
	private val userRequests = LinkedHashMap<File, Request>()
	private val backgroundRequests = LinkedHashMap<File, Request>()
	private var completed = 0

	/** Only says that there is work; the maps above are the work. */
	private val wakeups = Channel<Unit>(Channel.CONFLATED)

	private val _progress = MutableStateFlow(KotlinStubProgress())
	val progress: StateFlow<KotlinStubProgress> = _progress

	init {
		scope.launch(CoroutineName("KotlinStubGeneration")) {
			for (wakeup in wakeups) drain()
		}
	}

	/** Adds [batch] in one step: the worker sees all of it or none of it. Never blocks. */
	fun submit(
		batch: StubBatch,
		priority: Priority,
	) {
		val requests =
			(batch.remove - batch.generate).map { Request(it, Operation.REMOVE, priority) } +
				batch.generate.map { Request(it, Operation.GENERATE, priority) }
		if (requests.isEmpty()) return
		synchronized(lock) { requests.forEach(::put) }
		wakeups.trySend(Unit)
	}

	private fun put(request: Request) {
		// A scan must not push back a file the user has just saved; both read the same content.
		if (request.priority == Priority.BACKGROUND && request.file in userRequests) return
		backgroundRequests.remove(request.file)
		val queue = if (request.priority == Priority.USER) userRequests else backgroundRequests
		queue[request.file] = request
	}

	private suspend fun drain() {
		var lastFlush = System.nanoTime()
		while (true) {
			// Only with work waiting, so that an empty queue still reports itself idle.
			if (hasRequests()) guarded("wait for the project") { work.awaitReady() }
			val request = take() ?: break
			val outcome =
				guarded("process ${request.file}") {
					when (request.operation) {
						Operation.GENERATE -> work.generate(request.file) { isSuperseded(request) }
						Operation.REMOVE -> StubOutcome.DONE.also { work.remove(request.file) }
					}
				}
			if (outcome == StubOutcome.RETRY) retryLater(request)
			synchronized(lock) { completed++ }
			if (System.nanoTime() - lastFlush >= flushInterval.inWholeNanoseconds) {
				guarded("flush") { work.flush() }
				lastFlush = System.nanoTime()
			}
		}
		guarded("flush") { work.flush() }
	}

	private fun hasRequests(): Boolean = synchronized(lock) { userRequests.isNotEmpty() || backgroundRequests.isNotEmpty() }

	private fun take(): Request? =
		synchronized(lock) {
			val queue = userRequests.ifEmpty { backgroundRequests }
			val request = queue.values.firstOrNull()
			if (request == null) {
				completed = 0
				_progress.value = KotlinStubProgress()
			} else {
				queue.remove(request.file)
				val pending = userRequests.size + backgroundRequests.size + 1
				_progress.value = KotlinStubProgress(request.file, completed, completed + pending)
			}
			request
		}

	private fun isSuperseded(request: Request): Boolean =
		synchronized(lock) { request.file in userRequests || request.file in backgroundRequests }

	private fun retryLater(request: Request) {
		if (request.attempt >= MAX_RETRIES) {
			log.info("Giving up on the stubs of {} until its next change", request.file)
			return
		}
		scope.launch {
			delay(minOf(retryDelay * (1 shl request.attempt), MAX_RETRY_DELAY))
			val retry = Request(request.file, request.operation, request.priority, request.attempt + 1)
			synchronized(lock) { if (!isSuperseded(request)) put(retry) }
			wakeups.trySend(Unit)
		}
	}

	/** Runs [block] so that one file's failure, or its analysis being preempted, never ends the worker. */
	private suspend fun <R> guarded(
		what: String,
		block: suspend () -> R,
	): R? =
		try {
			block()
		} catch (e: CancellationException) {
			// The analysis scheduler cancels with this type too; only this coroutine's own end counts.
			currentCoroutineContext().ensureActive()
			log.warn("Cancelled while trying to {}", what, e)
			null
		} catch (e: Throwable) {
			// Throwable: compiler internals fail with Errors, and the worker must outlive them.
			log.error("Failed to {}", what, e)
			null
		}

	private companion object {
		private val log = LoggerFactory.getLogger(KotlinStubGenerationQueue::class.java)
		const val MAX_RETRIES = 8
		val MAX_RETRY_DELAY = 10.seconds
	}
}
