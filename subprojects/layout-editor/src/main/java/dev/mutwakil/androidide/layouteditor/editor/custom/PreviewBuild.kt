package dev.mutwakil.androidide.layouteditor.editor.custom

import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.project.AndroidModels.ProjectType
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.api.AndroidModule
import dev.mutwakil.androidide.projects.builder.BuildService
import dev.mutwakil.androidide.tooling.api.messages.BuildId
import dev.mutwakil.androidide.tooling.api.messages.BuildRunType
import dev.mutwakil.androidide.tooling.api.messages.TaskExecutionMessage
import dev.mutwakil.androidide.tooling.api.messages.result.TaskExecutionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.CompletableFuture

/** Builds what [ProjectViews] loads, without packaging an APK. */
internal class PreviewBuild private constructor(
	private val service: BuildService,
	private val module: AndroidModule,
	private val variant: String,
	private val assembleTask: String,
) {
	private val variantName = variant.replaceFirstChar(Char::uppercase)

	@Volatile
	private var isCancelled = false

	sealed interface Result {
		/** The files are at least as new as [startedAt], even if Gradle found nothing to write. */
		class Success(
			val startedAt: Long,
			val hasCode: Boolean,
			/** What was built. Another variant can be selected by now. */
			val target: BuildTarget,
		) : Result

		data object Failed : Result

		data object Cancelled : Result
	}

	/** Compiles the module with its libraries to dex files, and links its resources. */
	suspend fun buildViews(): Result = run(dexTasks(module.taskList.map { it.name }, variantName, assembleTask) + resourcesTask, hasCode = true)

	suspend fun linkResources(): Result = run(listOf(resourcesTask), hasCode = false)

	private val resourcesTask: String
		get() = "process${variantName}Resources"

	private suspend fun run(
		tasks: List<String>,
		hasCode: Boolean,
	): Result {
		val paths = tasks.map { "${module.path.removeSuffix(":")}:$it" }
		while (!isCancelled) {
			// Such as the one that saving the layout has started.
			while (service.isBuildInProgress && !isCancelled) delay(POLL_MILLIS)
			if (isCancelled) break
			val startedAt = System.currentTimeMillis()
			val id = service.nextBuildId(BuildRunType.TaskRun)
			val result =
				try {
					// A stage of its own, because cancelling the one of the service would skip its cleanup.
					val execution = service.executeTasks(TaskExecutionMessage(paths, id)).thenApply { it }
					cancelOnRequest(execution, id)
					execution.await()
				} catch (e: Exception) {
					if (e is CancellationException) throw e
					log.warn("Cannot run {}", paths, e)
					null
				}
			if (result?.failure == TaskExecutionResult.Failure.BUILD_IN_PROGRESS) continue
			if (isCancelled || result?.failure == TaskExecutionResult.Failure.BUILD_CANCELLED) break
			return if (result?.isSuccessful == true) Result.Success(startedAt, hasCode, BuildTarget(File(module.buildDirPath), variant)) else Result.Failed
		}
		return Result.Cancelled
	}

	/** Stops this build, or waiting for another one, which goes on. */
	fun cancel() {
		isCancelled = true
	}

	/** Returns when [execution] ends. The service knows its [id] only a while after it was submitted. */
	private suspend fun cancelOnRequest(
		execution: CompletableFuture<*>,
		id: BuildId,
	) {
		var isSent = false
		while (!execution.isDone) {
			if (isCancelled && !isSent && service.currentBuildId == id) {
				isSent = true
				runCatching { service.cancelCurrentBuild() }
			}
			delay(POLL_MILLIS)
		}
	}

	companion object {
		private const val POLL_MILLIS = 300L
		private val log = LoggerFactory.getLogger(PreviewBuild::class.java)

		/** Returns `null` if the project is not open in the IDE, or has no app to build the layout's module with. */
		fun of(layoutFile: File): PreviewBuild? {
			val service = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE) ?: return null
			if (!service.isToolingServerStarted()) return null
			val module = appOf(layoutFile) ?: return null
			val variant = module.getSelectedVariant() ?: return null
			return PreviewBuild(service, module, variant.name, variant.mainArtifact.assembleTaskName)
		}

		/** Where [buildViews] writes the files for [layoutFile], or `null` if the project is not open in the IDE. */
		fun targetOf(layoutFile: File): BuildTarget? =
			runCatching { appOf(layoutFile) }.getOrNull()?.let { app ->
				app.getSelectedVariant()?.let { BuildTarget(File(app.buildDirPath), it.name) }
			}

		/** The app to build for [layoutFile]. Only an app merges dex files, and those of its libraries are among them. */
		private fun appOf(layoutFile: File): AndroidModule? {
			val projects = IProjectManager.getInstance()
			val owner = projects.findModuleForFile(layoutFile) ?: return null
			return (owner as? AndroidModule)?.takeIf { it.projectType == ProjectType.ApplicationProject }
				?: projects.getAndroidAppModules().firstOrNull { app -> app.getCompileModuleProjects().any { it.path == owner.path } }
		}

		/** The tasks of [available] that write the variant's dex files and native libraries. A minified variant has none, so it is assembled. */
		fun dexTasks(
			available: Collection<String>,
			variantName: String,
			assembleTask: String,
		): List<String> {
			val name = Regex("merge(Ext|Lib|Project)?Dex${Regex.escape(variantName)}")
			val dex = available.filter(name::matches).distinct().ifEmpty { return listOf(assembleTask) }
			// For views that load a native library.
			return dex + listOf("merge${variantName}NativeLibs").filter { it in available }
		}
	}
}
