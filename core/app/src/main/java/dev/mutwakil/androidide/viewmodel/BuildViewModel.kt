package dev.mutwakil.androidide.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.models.ApkMetadata
import dev.mutwakil.androidide.project.AndroidModels
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.api.AndroidModule
import dev.mutwakil.androidide.projects.builder.BuildService
import dev.mutwakil.androidide.projects.models.assembleTaskOutputListingFile
import dev.mutwakil.androidide.tooling.api.messages.TaskExecutionMessage
import dev.mutwakil.androidide.tooling.api.messages.result.TaskExecutionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.coroutines.cancellation.CancellationException
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.app.BaseApplication

class BuildViewModel(
 private val projectManager: () -> IProjectManager = { IProjectManager.getInstance() },
 private val buildInProgressMessage: () -> String = {
		BaseApplication.baseInstance.getString(R.string.build_in_progress_warning)
	},
) : ViewModel() {

    private val log = LoggerFactory.getLogger(BuildViewModel::class.java)

    private val _buildState = MutableStateFlow<BuildState>(BuildState.Idle)
    val buildState: StateFlow<BuildState> = _buildState

    fun runQuickBuild(module: AndroidModule,
      variant: AndroidModels.AndroidVariant,
      launchInDebugMode: Boolean,
      onTerminalState: ((BuildState) -> Unit)? = null,
    ) {
        if (_buildState.value is BuildState.InProgress) {
            log.warn("Build is already in progress. Ignoring new request.")
            return
        }

        viewModelScope.launch {
            val reporter = RunReporter(onTerminalState)
            _buildState.value = BuildState.InProgress

            val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
            if (buildService == null) {
                reporter.finish(BuildState.Error("Build service not found."))
                return@launch
            }

            try {
                val taskName = "${module.path}:${variant.mainArtifact.assembleTaskName}"
                val message = TaskExecutionMessage(tasks = listOf(taskName))
                val result = buildService.executeTasks(message).await()

                if (result == null || !result.isSuccessful) {
                  	// A build the user stopped is not a failure, and it does not arrive as a
					// CancellationException -- the catch below only recognises the coroutine kind.
					// It comes back as a result carrying BUILD_CANCELLED, so without this the
					// user's own Stop finished as BuildState.Error("Task execution failed:
					// BUILD_CANCELLED"), with the enum name shown to them.
					if (result?.failure == TaskExecutionResult.Failure.BUILD_CANCELLED) {
						log.info("Build was cancelled by the user.")
						reporter.finish(BuildState.Idle)
						return@launch
					}
					// Another build claimed the slot after this action's isBuildInProgress check.
					if (result?.failure == TaskExecutionResult.Failure.BUILD_IN_PROGRESS) {
						throw RuntimeException(buildInProgressMessage())
					}
                    throw RuntimeException("Task execution failed: ${result?.failure}")
                }

                val outputListingFile = variant.mainArtifact.assembleTaskOutputListingFile
                    ?: throw RuntimeException("No output listing file found in project model.")

                val apkFile = ApkMetadata.findApkFile(outputListingFile)
                    ?: throw RuntimeException("No APK found in output listing file.")

                if (!apkFile.exists()) {
                    throw RuntimeException("APK file specified does not exist: $apkFile")
                }

                _buildState.value = BuildState.AwaitingInstall(apkFile, launchInDebugMode)

            } catch (e: Exception) {
                if (e is CancellationException) {
                    log.info("Build was cancelled by the user.")
                    _buildState.value = BuildState.Idle
                } else {
                    log.error("Quick Run failed.", e)
                    _buildState.value = BuildState.Error(e.message ?: "An unknown error occurred.")
                }
            }
        }
    }
    
    private inner class RunReporter(
		private val onTerminalState: ((BuildState) -> Unit)?,
	) {
		private var reported = false

		fun finish(state: BuildState) {
			_buildState.value = state
			if (!reported) {
				reported = true
				onTerminalState?.invoke(state)
			}
		}
	}

    /** Call this after the installation attempt to reset the state. */
    fun installationAttempted() {
        if (_buildState.value is BuildState.AwaitingInstall) {
            _buildState.value = BuildState.Idle
        }
    }
}