package dev.mutwakil.androidide.plugins.services

import kotlinx.coroutines.flow.Flow
import dev.mutwakil.androidide.plugins.extensions.CommandOutput
import dev.mutwakil.androidide.plugins.extensions.CommandResult
import dev.mutwakil.androidide.plugins.extensions.CommandSpec

interface IdeCommandService {
	fun executeCommand(
		spec: CommandSpec,
		timeoutMs: Long = 600_000,
	): CommandExecution

	fun isCommandRunning(executionId: String): Boolean

	fun cancelCommand(executionId: String): Boolean

	fun getRunningCommandCount(): Int
}

interface CommandExecution {
	val executionId: String
	val output: Flow<CommandOutput>

	suspend fun await(): CommandResult

	fun cancel()
}
