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

import dev.mutwakil.androidide.eventbus.events.BuildCompletedEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.file.FileContentChangedEvent
import dev.mutwakil.androidide.eventbus.events.file.FileCreationEvent
import dev.mutwakil.androidide.eventbus.events.file.FileDeletionEvent
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import dev.mutwakil.androidide.lsp.kotlin.stubs.KotlinJavaStubResult
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.projects.api.Workspace
import dev.mutwakil.androidide.projects.models.ArtifactScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the Java stubs of the open project's Kotlin sources up to date.
 *
 * Turns file events into queue batches, generates through [generate], stores through one
 * [KotlinStubStore] per module, and reports the modules whose stubs changed to [onStubsChanged].
 *
 * It knows the language servers only as these functions, so neither depends on the other or on it.
 *
 * @param scope Ends the coordinator when cancelled. Must run on background threads.
 * @param workspace The open project, or null while none is.
 * @param projectUpdates Emits whenever the Kotlin compiler is ready for a new or changed project.
 * @param awaitIndexed Waits until the project's classes are indexed. Nothing is generated before, so
 *   the two never compete for the CPU while a project opens.
 */
class KotlinStubCoordinator(
	private val scope: CoroutineScope,
	private val generatorVersion: Int,
	private val workspace: () -> Workspace?,
	projectUpdates: Flow<*>,
	private val awaitIndexed: suspend () -> Unit,
	private val generate: suspend (File) -> KotlinJavaStubResult,
	private val onStubsChanged: (Set<ModuleProject>) -> Unit,
) : KotlinStubWork {
	private class Target(
		val module: ModuleProject,
		val scope: ArtifactScope,
	)

	/** By module directory, which outlives the [ModuleProject] instances a sync replaces. */
	private val stores = ConcurrentHashMap<String, KotlinStubStore>()
	private val changedModuleDirs: MutableSet<String> = ConcurrentHashMap.newKeySet()
	private val reconciling = Mutex()

	private val queue = KotlinStubGenerationQueue(scope, this)

	private val batchLock = Any()

	// Guarded by batchLock.
	private var openBatches = 0
	private val batched = LinkedHashSet<File>()

	/** For showing the generation in the editor. */
	val progress: StateFlow<KotlinStubProgress> = queue.progress

	init {
		scope.launch { projectUpdates.collect { reconcile() } }
	}

	/**
	 * Runs [block], a save of several files, and queues every Kotlin file it reports through its
	 * argument as one batch at the end. Save events arriving meanwhile join the batch.
	 */
	suspend fun <T> saveBatch(block: suspend ((File) -> Unit) -> T): T {
		synchronized(batchLock) { openBatches++ }
		try {
			return block { file -> onSaved(file) }
		} finally {
			val files =
				synchronized(batchLock) {
					if (--openBatches == 0) batched.toSet().also { batched.clear() } else emptySet()
				}
			submitChanged(files)
		}
	}

	private fun onSaved(file: File) {
		if (!isKotlinSource(file)) return
		val isBatched = synchronized(batchLock) { (openBatches > 0).also { if (it) batched += file } }
		if (!isBatched) submitChanged(setOf(file))
	}

	private fun submitChanged(files: Set<File>) = queue.submit(StubBatch(generate = files), KotlinStubGenerationQueue.Priority.USER)

	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onDocumentSaved(event: DocumentSaveEvent) = onSaved(event.savedFile.toFile())

	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onFileContentChanged(event: FileContentChangedEvent) = onSaved(event.file)

	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onFileCreated(event: FileCreationEvent) = submitChanged(kotlinSourcesIn(event.file))

	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onFileDeleted(event: FileDeletionEvent) = submitMoved(from = event.file, to = null)

	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onFileRenamed(event: FileRenameEvent) = submitMoved(from = event.file, to = event.newFile)

	/** A build can create the classes that earlier stubs could not resolve, and Kotlin sources of its own. */
	@Subscribe(threadMode = ThreadMode.ASYNC)
	fun onBuildCompleted(
		@Suppress("UNUSED_PARAMETER") event: BuildCompletedEvent,
	) {
		scope.launch { reconcile() }
	}

	/** One batch for both sides, so a class that only moved is never missing in between. */
	private fun submitMoved(
		from: File,
		to: File?,
	) {
		scope.launch {
			// The path is gone, so only the records know which sources a directory held.
			val removed = modules().flatMapTo(LinkedHashSet()) { storeOf(it).sourcesUnder(from) }
			val batch = StubBatch(generate = to?.let(::kotlinSourcesIn).orEmpty(), remove = removed)
			queue.submit(batch, KotlinStubGenerationQueue.Priority.USER)
		}
	}

	/** Deletes the stubs that no longer apply and queues every source whose stubs are missing or outdated. */
	private suspend fun reconcile() =
		reconciling.withLock {
			// Before deleting anything: stubs that are gone stay gone until the indexing ends.
			awaitIndexed()
			val outdated = LinkedHashSet<File>()
			for (module in modules()) {
				try {
					val result = storeOf(module).reconcile(kotlinSourcesOf(module))
					if (result.changed) markChanged(module)
					outdated += result.outdated
				} catch (e: IOException) {
					log.error("Failed to reconcile the Kotlin stubs of {}", module.path, e)
				}
			}
			log.info("{} Kotlin sources need stubs", outdated.size)
			if (outdated.isEmpty()) {
				flush()
			} else {
				queue.submit(StubBatch(generate = outdated), KotlinStubGenerationQueue.Priority.BACKGROUND)
			}
		}

	override suspend fun generate(
		source: File,
		isSuperseded: () -> Boolean,
	): StubOutcome {
		val target = if (source.isFile) targetOf(source) else null
		if (target == null) {
			// Deleted meanwhile, or in a source set the selected variant does not compile.
			remove(source)
			return StubOutcome.DONE
		}
		val store = storeOf(target.module)
		if (store.isCurrent(source, target.scope)) return StubOutcome.DONE

		return when (val result = generate(source)) {
			is KotlinJavaStubResult.Unavailable -> {
				log.debug("No stubs for {}: {}", source, result.reason)
				if (result.canRetry) StubOutcome.RETRY else StubOutcome.DONE
			}

			is KotlinJavaStubResult.Generated -> {
				if (isSuperseded()) return StubOutcome.DONE
				val stubs = GeneratedStubs(result.sourceHash, result.stubs, result.hasUnresolvedTypes)
				val change = store.update(source, target.scope, stubs) ?: return StubOutcome.RETRY
				apply(change, target.module)
				StubOutcome.DONE
			}
		}
	}

	override suspend fun remove(source: File) {
		val module = workspace()?.findModuleForFile(source) ?: return
		apply(storeOf(module).remove(source), module)
	}

	private suspend fun apply(
		change: StubChange,
		module: ModuleProject,
	) {
		if (change.changed) markChanged(module)
		// Their own content has not changed, so they would pass for current.
		change.regenerate.forEach { storeOf(module).invalidate(it) }
		queue.submit(StubBatch(generate = change.regenerate.toSet()), KotlinStubGenerationQueue.Priority.BACKGROUND)
	}

	override suspend fun awaitReady() = awaitIndexed()

	override suspend fun flush() {
		val dirs = changedModuleDirs.toSet()
		if (dirs.isEmpty()) return
		changedModuleDirs.removeAll(dirs)
		onStubsChanged(modules().filterTo(HashSet()) { it.projectDirPath in dirs })
	}

	private fun markChanged(module: ModuleProject) {
		changedModuleDirs += module.projectDirPath
	}

	private fun modules(): List<ModuleProject> = workspace()?.subProjects.orEmpty().filterIsInstance<ModuleProject>()

	private fun storeOf(module: ModuleProject): KotlinStubStore =
		stores.computeIfAbsent(module.projectDirPath) { dir ->
			KotlinStubStore(File(dir), module::getJavaStubsSourceDir, generatorVersion)
		}

	private fun targetOf(source: File): Target? {
		val module = workspace()?.findModuleForFile(source) ?: return null
		val scope = module.getArtifactScopes().firstOrNull { scope -> module.getSourceDirectories(scope).any(source::startsWith) }
		return scope?.let { Target(module, it) }
	}

	private fun kotlinSourcesOf(module: ModuleProject): Map<File, ArtifactScope> {
		val sources = LinkedHashMap<File, ArtifactScope>()
		// First scope wins, as in targetOf.
		module.getArtifactScopes().forEach { scope ->
			module.getSourceDirectories(scope).forEach { dir -> kotlinSourcesIn(dir).forEach { sources.putIfAbsent(it, scope) } }
		}
		return sources
	}

	private fun kotlinSourcesIn(file: File): Set<File> = file.walk().filter { isKotlinSource(it) && it.isFile }.toSet()

	private fun isKotlinSource(file: File) = file.extension == "kt"

	private companion object {
		private val log = LoggerFactory.getLogger(KotlinStubCoordinator::class.java)
	}
}
