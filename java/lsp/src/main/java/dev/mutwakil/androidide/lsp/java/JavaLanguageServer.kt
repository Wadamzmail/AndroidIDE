/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */
package dev.mutwakil.androidide.lsp.java

import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSelectedEvent
import dev.mutwakil.androidide.indexing.jvm.JarIndexingService
import dev.mutwakil.androidide.indexing.jvm.JvmGeneratedIndexingService
import dev.mutwakil.androidide.indexing.jvm.JvmLibraryIndexingService
import dev.mutwakil.androidide.indexing.jvm.JvmModuleOutputIndexingService
import dev.mutwakil.androidide.javac.services.fs.CacheFSInfoSingleton
import dev.mutwakil.androidide.javac.services.fs.CachingJarFileSystemProvider
import dev.mutwakil.androidide.lsp.api.ILanguageClient
import dev.mutwakil.androidide.lsp.api.ILanguageServer
import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.internal.model.CachedCompletion
import dev.mutwakil.androidide.lsp.java.actions.JavaCodeActionsMenu
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.compiler.SourceFileManager
import dev.mutwakil.androidide.lsp.java.models.JavaServerSettings
import dev.mutwakil.androidide.lsp.java.providers.CodeFormatProvider
import dev.mutwakil.androidide.lsp.java.providers.CompletionProvider
import dev.mutwakil.androidide.lsp.java.providers.DefinitionProvider
import dev.mutwakil.androidide.lsp.java.providers.JavaDiagnosticProvider
import dev.mutwakil.androidide.lsp.java.providers.JavaSelectionProvider
import dev.mutwakil.androidide.lsp.java.providers.JavaHoverProvider
import dev.mutwakil.androidide.lsp.java.providers.ReferenceProvider
import dev.mutwakil.androidide.lsp.java.providers.SignatureProvider
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinitionFinder
import dev.mutwakil.androidide.lsp.java.providers.snippet.JavaSnippetRepository
import dev.mutwakil.androidide.lsp.java.utils.AnalyzeTimer
import dev.mutwakil.androidide.lsp.java.utils.CancelChecker.Companion.isCancelled
import dev.mutwakil.androidide.lsp.java.utils.isKotlinStubFile
import dev.mutwakil.androidide.lsp.models.CodeFormatResult
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.DefinitionParams
import dev.mutwakil.androidide.lsp.models.DefinitionResult
import dev.mutwakil.androidide.lsp.models.DiagnosticResult
import dev.mutwakil.androidide.lsp.models.ExpandSelectionParams
import dev.mutwakil.androidide.lsp.models.FailureType
import dev.mutwakil.androidide.lsp.models.FormatCodeParams
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.lsp.models.LSPFailure
import dev.mutwakil.androidide.lsp.models.ReferenceParams
import dev.mutwakil.androidide.lsp.models.ReferenceResult
import dev.mutwakil.androidide.lsp.models.SignatureHelp
import dev.mutwakil.androidide.lsp.models.SignatureHelpParams
import dev.mutwakil.androidide.lsp.util.LSPEditorActions
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.projects.FileManager.getActiveDocumentCount
import dev.mutwakil.androidide.projects.IProjectManager.Companion.getInstance
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.projects.api.Workspace
import dev.mutwakil.androidide.utils.DocumentUtils
import dev.mutwakil.androidide.utils.VMUtils
import dev.mutwakil.androidide.zipfs2.listing.JarListingCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

class JavaLanguageServer : ILanguageServer {
	private val completionProvider: CompletionProvider = CompletionProvider()
	private val diagnosticProvider = JavaDiagnosticProvider()
	override var client: ILanguageClient? = null
		private set

	private var _settings: IServerSettings? = null

	@VisibleForTesting
	internal var selectedFile: Path? = null
		private set
	private val timer = AnalyzeTimer { analyzeSelected() }

	/**
	 * The last completion result, guarded against a reset racing its own store. Read from
	 * completion requests and reset from the indexing-state collector, so it crosses threads.
	 */
	private val completionCache = CompletionCacheGuard()

	private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private var indexingStateCollectorJob: Job? = null

	val settings: IServerSettings
		get() {
			return _settings ?: JavaServerSettings
				.getInstance()
				.also { _settings = it }
		}

	override val serverId: String = SERVER_ID

	// override val debugAdapter: IDebugAdapter = JavaDebugAdapter()

	companion object {
		const val SERVER_ID = "ide.lsp.java"
		private val log = LoggerFactory.getLogger(JavaLanguageServer::class.java)
	}

	init {
		applySettings(JavaServerSettings.getInstance())

		if (!EventBus.getDefault().isRegistered(this)) {
			EventBus.getDefault().register(this)
		}

		val indexingServiceManager = ProjectManagerImpl.getInstance().indexingServiceManager
		val context = BaseApplication.baseInstance
		val tracker = indexingServiceManager.progressTracker
		val unreadableJarFilter = indexingServiceManager::filterNewlyUnreadableJars
		indexingServiceManager.register(
			service =
				JvmLibraryIndexingService(
					context = context,
					progressTracker = tracker,
					unreadableJarFilter = unreadableJarFilter,
				),
		)
		indexingServiceManager.register(
			service =
				JvmGeneratedIndexingService(
					context = context,
					progressTracker = tracker,
					unreadableJarFilter = unreadableJarFilter,
				),
		)
		indexingServiceManager.register(
			service =
				JvmModuleOutputIndexingService(
					context = context,
					progressTracker = tracker,
					unreadableJarFilter = unreadableJarFilter,
				),
		)

		JavaSnippetRepository.init()
	}

	override fun shutdown() {
		// (this.debugAdapter as? AutoCloseable?)?.close()
		JavaCompilerProvider.getInstance().destroy()
		val closeJarFileSystems = CachingJarFileSystemProvider.detach()
		SourceFileManager.clearCache(closeJarFileSystems)
		CacheFSInfoSingleton.clearCache()
		EventBus.getDefault().unregister(this)
		timer.cancel()
		serverScope.cancel()
		// Last, so a throwing listener cannot skip the rest; the listings would otherwise outlive the project.
		JarListingCache.SHARED.clear()
	}

	override fun connectClient(client: ILanguageClient?) {
		this.client = client
	}

	override fun applySettings(settings: IServerSettings?) {
		this._settings = settings
	}

	override fun setupWithProject(workspace: Workspace) {
		LSPEditorActions.ensureActionsMenuRegistered(JavaCodeActionsMenu)

		// A sync can change the modules and their dependencies; the generated scope follows builds instead.
		val indexingServiceManager = ProjectManagerImpl.getInstance().indexingServiceManager
		for (serviceId in listOf(JvmLibraryIndexingService.ID, JvmModuleOutputIndexingService.ID)) {
			(indexingServiceManager.getService(serviceId) as? JarIndexingService)?.refresh()
		}

		/*
		 * Closing a project nulls ProjectManagerImpl's indexing service manager and a later
		 * access recreates it, so the collector is restarted here against whichever instance is
		 * current rather than assumed to still be the one it was started against.
		 */
		indexingStateCollectorJob?.cancel()
		indexingStateCollectorJob =
			serverScope.launch {
				collectIndexingPassResets(indexingServiceManager.finishedPasses) {
					completionCache.reset()
				}
			}

		// Once we have project initialized
		// Destory the NO_MODULE_COMPILER instance
		JavaCompilerService.NO_MODULE_COMPILER.destroy()

		// Clear the cached JAR file systems for R.jar, and the superseded ones
		// Using the cached instance will result in completions not being updated for updated resources
		// TODO Clearing caches for JAR files ending with '/R.jar' is probably not a good idea
		//    Maybe this could be improved by using data from the AndroidModule project model
		val closeJarFileSystems = CachingJarFileSystemProvider.detach { path -> path.endsWith("/R.jar") }

		// Clear cached file managers. A compile may still use one, and with it those JAR file systems.
		SourceFileManager.clearCache(closeJarFileSystems)

		// Clear cached module-specific compilers
		JavaCompilerProvider.getInstance().destroy()

		// Cache classpath locations
		for (subModule in workspace.subProjects) {
			if (subModule !is ModuleProject || subModule.path == workspace.rootProject.path) {
				continue
			}
			SourceFileManager.forModule(subModule)
		}
		startOrRestartAnalyzeTimer()
	}

	override fun complete(params: CompletionParams?): CompletionResult {
		val compiler = getCompiler(params!!.file)
		if (!settings.completionsEnabled() || !completionProvider.canComplete(params.file) || isOutsideSelectedVariant(params.file)) {
			return CompletionResult.EMPTY
		}

		if (diagnosticProvider.isAnalyzing()) {
			log.warn("Cancelling source code analysis due to completion request")
			diagnosticProvider.cancel()
		}

		val generationAtStart = completionCache.currentGeneration()
		completionProvider.reset(
			compiler,
			settings,
			completionCache.cachedCompletion,
		) { candidate: CachedCompletion ->
			completionCache.store(candidate, generationAtStart)
		}

		return completionProvider.complete(params)
	}

	override suspend fun findReferences(params: ReferenceParams): ReferenceResult {
		val compiler = getCompiler(params.file)
		return if (!settings.referencesEnabled() || isOutsideSelectedVariant(params.file)) {
			ReferenceResult(emptyList())
		} else {
			ReferenceProvider(compiler, params.cancelChecker).findReferences(params)
		}
	}

	/** Set while the Kotlin server runs; without it a definition in Kotlin is not found. */
	@Volatile
	var kotlinDefinitionFinder: KotlinDefinitionFinder? = null

	override suspend fun findDefinition(params: DefinitionParams): DefinitionResult {
		val compiler = getCompiler(params.file)
		return if (!settings.definitionsEnabled() || isOutsideSelectedVariant(params.file)) {
			DefinitionResult(emptyList())
		} else {
			val provider = DefinitionProvider(compiler, settings, params.cancelChecker)
			val result = provider.findDefinition(params)
			val location = provider.kotlinDefinition?.let { kotlinDefinitionFinder?.find(it, params.cancelChecker, isExact = false) }
			if (location == null) result else DefinitionResult(listOf(location))
		}
	}

	/** The Kotlin server's hover, asked for what a stub declares; set along with [kotlinDefinitionFinder]. */
	@Volatile
	var kotlinHover: (suspend (HoverParams) -> Hover?)? = null

	override val supportsHover: Boolean
		get() = true

	override suspend fun hover(params: HoverParams): Hover? {
		if (!DocumentUtils.isJavaFile(params.file) || isOutsideSelectedVariant(params.file)) return null
		val provider = JavaHoverProvider(getCompiler(params.file), params.cancelChecker)
		val hover = provider.hover(params)
		val location =
			provider.kotlinDefinition?.let { kotlinDefinitionFinder?.find(it, params.cancelChecker, isExact = true) } ?: return hover
		return kotlinHover?.invoke(HoverParams(location.file, location.range.start, params.cancelChecker)) ?: hover
	}

	override suspend fun expandSelection(params: ExpandSelectionParams): Range {
		val compiler = getCompiler(params.file)
		return if (!settings.smartSelectionsEnabled()) {
			params.selection
		} else {
			JavaSelectionProvider(compiler).expandSelection(params)
		}
	}

	override suspend fun signatureHelp(params: SignatureHelpParams): SignatureHelp {
		val compiler = getCompiler(params.file)
		return if (!settings.signatureHelpEnabled() || isOutsideSelectedVariant(params.file)) {
			SignatureHelp(emptyList(), -1, -1)
		} else {
			SignatureProvider(compiler, params.cancelChecker).signatureHelp(params)
		}
	}

	override suspend fun analyze(file: Path): DiagnosticResult {
		if (!settings.diagnosticsEnabled() || !DocumentUtils.isJavaFile(file) || isKotlinStubFile(file)) {
			return DiagnosticResult.NO_UPDATE
		}

		return if (!settings.codeAnalysisEnabled()) {
			DiagnosticResult.NO_UPDATE
		} else {
			diagnosticProvider.analyze(file)
		}
	}

	/**
	 * Makes completion and diagnostics use the current Kotlin stubs of [modules]. Call it from a
	 * background thread after stubs were written or deleted, once per batch: it drops every compiler
	 * that sees them, and waits for a compile in progress.
	 */
	fun onKotlinStubsChanged(modules: Collection<ModuleProject>) {
		if (modules.isEmpty()) return
		SourceFileManager.invalidateKotlinStubs()
		JavaCompilerProvider.getInstance().dropCompilersSeeingStubsOf(modules)
		completionCache.reset()
		// Diagnostics are cached by the Java file's own timestamp, which a Kotlin change does not touch.
		diagnosticProvider.clearTimestamps()
		if (selectedFile != null) startOrRestartAnalyzeTimer()
	}

	override fun formatCode(params: FormatCodeParams?): CodeFormatResult = CodeFormatProvider(settings).format(params)

	override fun handleFailure(failure: LSPFailure?): Boolean {
		return when (failure!!.type) {
			FailureType.COMPLETION -> {
				if (isCancelled(failure.error)) {
					return true
				}
				JavaCompilerProvider.getInstance().destroy()
				true
			}
		}
	}

	/** Whether [file] is in a module but not compiled by its selected variant, so it gets no analysis. */
	private fun isOutsideSelectedVariant(file: Path): Boolean =
		ProjectManagerImpl.getInstance().workspace?.isOutsideSelectedVariant(file) == true

	@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
	fun getCompiler(file: Path?): JavaCompilerService {
		if (!DocumentUtils.isJavaFile(file)) {
			return JavaCompilerService.NO_MODULE_COMPILER
		}
		val module =
			ProjectManagerImpl.getInstance().findModuleForFile(file!!)
				?: return JavaCompilerService.NO_MODULE_COMPILER
		return JavaCompilerProvider.get(module, file)
	}

	private fun startOrRestartAnalyzeTimer() {
		if (VMUtils.isJvm) {
			return
		}
		if (!timer.isStarted) {
			timer.start()
		} else {
			timer.restart()
		}
	}

	@Subscribe(threadMode = ThreadMode.ASYNC)
	@Suppress("unused")
	fun onContentChange(event: DocumentChangeEvent) {
		if (!DocumentUtils.isJavaFile(event.changedFile) || isKotlinStubFile(event.changedFile)) {
			return
		}

		// TODO Find an alternative to efficiently update changeDelta in JavaCompilerService instance
		JavaCompilerService.NO_MODULE_COMPILER.onDocumentChange(event)
		val module =
			getInstance()
				.findModuleForFile(event.changedFile)
		val changedScope = module?.artifactScopeOf(event.changedFile)
		if (module != null && changedScope != null) {
			JavaCompilerProvider.getInstance().forModule(module, changedScope).onDocumentChange(event)
			// Scopes that compile against the changed one (tests against main or fixtures) are stale now.
			JavaCompilerProvider.getInstance().invalidateScopesSeeing(module, changedScope)
		}
		startOrRestartAnalyzeTimer()
	}

	@Subscribe(threadMode = ThreadMode.ASYNC)
	@Suppress("unused")
	fun onFileSelected(event: DocumentSelectedEvent) {
		if (isKotlinStubFile(event.selectedFile)) return
		// Closing the previous target cancelled the timer, along with any pass still pending.
		val hadNoTarget = selectedFile == null
		selectedFile = event.selectedFile
		if (hadNoTarget) startOrRestartAnalyzeTimer()
	}

	@Subscribe(threadMode = ThreadMode.ASYNC)
	@Suppress("unused")
	fun onFileOpened(event: DocumentOpenEvent) {
		if (isKotlinStubFile(event.openedFile)) return
		selectedFile = event.openedFile
		startOrRestartAnalyzeTimer()
	}

	@Subscribe(threadMode = ThreadMode.ASYNC)
	@Suppress("unused")
	fun onFileClosed(event: DocumentCloseEvent) {
		if (!isKotlinStubFile(event.closedFile)) {
			diagnosticProvider.clearTimestamp(event.closedFile)
		}

		// A stub that stays open is never selected here, so it cannot replace the closed file.
		// Also after a stub closes: it may be the last open document.
		if (event.closedFile == selectedFile || getActiveDocumentCount() == 0) {
			selectedFile = null
			timer.cancel()
		}
	}

	private fun analyzeSelected() {
		val file = selectedFile ?: return
		if (client == null) return

		if (!Files.exists(file)) return

		CoroutineScope(Dispatchers.Default).launch {
			val result = analyze(file)
			withContext(Dispatchers.Main) {
				client?.publishDiagnostics(result)
			}
		}
	}
}

/**
 * Collects [finishedPasses], invoking [onIndexingFinished] every time it changes, which is every
 * time at least one indexing pass has finished.
 *
 * A cached completion computed before or while a pass ran can be missing symbols the index has
 * since gained, so the cache must be dropped when a pass finishes, not on every intermediate
 * progress update. The count is collected rather than the indexing state because the state is
 * conflated: a short pass, such as the one after a build, can start and finish between two
 * collections and leave no trace in it.
 */
internal suspend fun collectIndexingPassResets(
	finishedPasses: StateFlow<Long>,
	onIndexingFinished: () -> Unit,
) {
	var seen = finishedPasses.value
	finishedPasses.collect { current ->
		if (current != seen) {
			seen = current
			onIndexingFinished()
		}
	}
}

/**
 * A completion cache guarded by a generation counter, so a reset that happens while a completion
 * is in flight cannot be clobbered by that completion's own (now-stale) result.
 *
 * [reset] bumps the generation before clearing the cache. [store] only takes effect if the
 * generation captured by [currentGeneration] at the start of that completion is still current;
 * [reset] and [store] are mutually exclusive, so there is no window in which a [store] can read
 * the pre-reset generation and still land after [reset] has cleared the cache.
 */
internal class CompletionCacheGuard {
	private val generation = AtomicLong(0)
	private val lock = Any()

	@Volatile
	var cachedCompletion: CachedCompletion = CachedCompletion.EMPTY
		private set

	/** The generation to capture at the start of a completion, for a later [store] call. */
	fun currentGeneration(): Long = generation.get()

	/** Caches [candidate], unless a [reset] has run since [capturedGeneration] was captured. */
	fun store(
		candidate: CachedCompletion,
		capturedGeneration: Long,
	) {
		synchronized(lock) {
			if (generation.get() == capturedGeneration) {
				cachedCompletion = candidate
			}
		}
	}

	/** Bumps the generation and drops the cache, so no in-flight [store] can land after this. */
	fun reset() {
		synchronized(lock) {
			generation.incrementAndGet()
			cachedCompletion = CachedCompletion.EMPTY
		}
	}
}
