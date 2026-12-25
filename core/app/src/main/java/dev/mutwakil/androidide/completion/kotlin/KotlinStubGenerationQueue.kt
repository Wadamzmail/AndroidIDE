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

import dev.mutwakil.androidide.projects.api.ModuleProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Path

/**
 * Plain output from one successful Kotlin analysis.
 *
 * [sourceHash] must be the SHA-256 of the exact saved source snapshot analyzed by the generator.
 * An unavailable analysis must return null; an empty [generatedStubs] map is a successful result
 * and means that the source currently contributes no Java-visible declarations.
 */
data class KotlinStubGenerationResult(
	val sourceHash: String,
	val generatedStubs: Map<String, String>,
)

/**
 * Serializes Kotlin stub generation and persistence for one Gradle module.
 *
 * Enqueue operations only validate paths and update an in-memory, path-keyed pending map. A single
 * worker performs analysis and persistence off the caller thread. The pending map is the source of
 * truth; a conflated channel is only a wake-up signal, so save-all does not create one coroutine or
 * one unbounded channel message per file.
 *
 * The generator callback must use the Kotlin LSP's supported Analysis API entry point and must return
 * only plain data. It must not retain PSI or Analysis API objects.
 */
class KotlinStubGenerationQueue(
	module: ModuleProject,
	private val manager: KotlinStubManager,
	scope: CoroutineScope,
	private val generate: suspend (File) -> KotlinStubGenerationResult?,
) {
	private val moduleRoot = File(module.projectDirPath).toPath().toAbsolutePath().normalize()
	private val mutex = Mutex()
	private val pending = LinkedHashMap<Path, Request>()
	private val wakeups = Channel<Unit>(Channel.CONFLATED)
	private var nextRevision = 0L
	private var nextBatchId = 0L
	private var closed = false

	private val worker: Job =
		scope.launch(CoroutineName("KotlinStubGenerationQueue:" + module.path)) {
			for (ignored in wakeups) {
				drainPending()
			}
		}

	/**
	 * Atomically enqueues every source in [sourceFiles] as one batch.
	 *
	 * All paths are normalized and validated before the queue lock is acquired. The complete batch is
	 * then inserted while holding one lock and the worker is signalled once. If validation fails, no
	 * entry from this batch is visible to the worker.
	 *
	 * Returns the batch ID, or 0 for an empty batch.
	 */
	suspend fun enqueueBatch(sourceFiles: Collection<File>): Long {
		val paths = sourceFiles.map(::validateSourcePath).distinct()
		if (paths.isEmpty()) return 0L

		return mutex.withLock {
			check(!closed) { "Kotlin stub generation queue is closed" }
			val batchId = ++nextBatchId
			paths.forEach { path ->
				pending[path] = Request(path, Operation.Generate, ++nextRevision, batchId)
			}
			wakeups.trySend(Unit).getOrThrow()
			batchId
		}
	}

	/** Enqueues removal for a deleted or renamed Kotlin source. */
	suspend fun enqueueRemoval(sourceFile: File): Long {
		val path = validateSourcePath(sourceFile)
		return mutex.withLock {
			check(!closed) { "Kotlin stub generation queue is closed" }
			val batchId = ++nextBatchId
			pending[path] = Request(path, Operation.Remove, ++nextRevision, batchId)
			wakeups.trySend(Unit).getOrThrow()
			batchId
		}
	}

	/**
	 * Stops accepting work, discards requests not yet started, and cancels the active worker.
	 *
	 * Already committed files remain valid. Project-open reconciliation or a later save can enqueue
	 * any work that was pending when shutdown began.
	 */
	suspend fun shutdown() {
		mutex.withLock {
			closed = true
			pending.clear()
			wakeups.close()
		}
		worker.cancelAndJoin()
	}

	private suspend fun drainPending() {
		while (true) {
			val batch =
				mutex.withLock {
					if (pending.isEmpty()) {
						emptyList()
					} else {
						pending.values.toList().also { pending.clear() }
					}
				}
			if (batch.isEmpty()) return

			for (request in batch) {
				if (isSuperseded(request)) continue
				try {
					process(request)
				} catch (error: CancellationException) {
					// Scheduler preemption is also a CancellationException, but it must not kill the
					// module's long-lived worker. A real queue/job cancellation still propagates.
					currentCoroutineContext().ensureActive()
					logger.warn(
						"Kotlin stub request was cancelled or preempted (source={}, batch={})",
						request.path,
						request.batchId,
						error,
					)
				} catch (error: Exception) {
					logger.warn(
						"Failed to process Kotlin stub request (operation={}, source={}, batch={})",
						request.operation,
						request.path,
						request.batchId,
						error,
					)
				}
			}
		}
	}

	private suspend fun process(request: Request) {
		val sourceFile = request.path.toFile()
		when (request.operation) {
			Operation.Remove -> manager.remove(sourceFile)
			Operation.Generate -> {
				if (!sourceFile.isFile) {
					manager.remove(sourceFile)
					return
				}

				val result = generate(sourceFile) ?: return
				// Do not persist a result if a newer save/delete arrived while analysis was running.
				if (isSuperseded(request)) return
				manager.update(sourceFile, result.generatedStubs, result.sourceHash)
			}
		}
	}

	private suspend fun isSuperseded(request: Request): Boolean =
		mutex.withLock {
			pending[request.path]?.revision?.let { it > request.revision } == true
		}

	private fun validateSourcePath(file: File): Path {
		val path = file.toPath().toAbsolutePath().normalize()
		require(path.startsWith(moduleRoot)) { "Kotlin source is outside module: $path" }
		require(path.fileName?.toString()?.endsWith(".kt") == true) {
			"Only .kt files can be queued for Java stub generation: $path"
		}
		return path
	}

	private enum class Operation {
		Generate,
		Remove,
	}

	private data class Request(
		val path: Path,
		val operation: Operation,
		val revision: Long,
		val batchId: Long,
	)

	private companion object {
		private val logger = LoggerFactory.getLogger(KotlinStubGenerationQueue::class.java)
	}
}
