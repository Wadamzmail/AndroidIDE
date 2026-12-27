package dev.mutwakil.androidide.viewmodel

import java.io.File

/** Represents the state of a build-and-install process. */
sealed class BuildState {
	object Idle : BuildState()

	object InProgress : BuildState()

	data class AwaitingInstall(
		val apkFile: File,
		val launchInDebugMode: Boolean,
	) : BuildState()

	/** A plugin project was built into [aipFile], which waits for the user to install it. */
	data class AwaitingPluginInstall(
		val aipFile: File,
	) : BuildState()

	data class Success(
		val message: String,
	) : BuildState()

	data class Error(
		val reason: String,
	) : BuildState()
}
