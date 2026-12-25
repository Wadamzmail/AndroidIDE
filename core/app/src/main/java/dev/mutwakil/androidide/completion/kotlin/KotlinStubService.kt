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

import dev.mutwakil.androidide.lsp.java.JavaLanguageServer
import dev.mutwakil.androidide.lsp.kotlin.KotlinLanguageServer
import dev.mutwakil.androidide.projects.IProjectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.greenrobot.eventbus.EventBus
import java.io.File

/**
 * Connects the [KotlinStubCoordinator] to the language servers of the open project, for as long as
 * they run. Started and stopped with them by `LspHandler`.
 */
object KotlinStubService {
	private class Session(
		val scope: CoroutineScope,
		val coordinator: KotlinStubCoordinator,
		val kotlinServer: KotlinLanguageServer,
	)

	private val session = MutableStateFlow<Session?>(null)

	/** The generation of the open project's stubs, whichever project that is. Collect it to show progress. */
	@OptIn(ExperimentalCoroutinesApi::class)
	val progress: Flow<KotlinStubProgress> =
		session.flatMapLatest { it?.coordinator?.progress ?: flowOf(KotlinStubProgress()) }

	/** Does nothing when already running for [kotlinServer]. */
	@Synchronized
	fun start(
		kotlinServer: KotlinLanguageServer,
		javaServer: JavaLanguageServer,
	) {
		if (session.value?.kotlinServer === kotlinServer) return
		stop()
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
		val coordinator =
			KotlinStubCoordinator(
				scope = scope,
				generatorVersion = KotlinLanguageServer.JAVA_STUBS_VERSION,
				workspace = { IProjectManager.getInstance().workspace },
				projectUpdates = kotlinServer.projectUpdates.filter { it > 0 },
				generate = { file -> kotlinServer.generateJavaStubs(file.toPath()) },
				onStubsChanged = javaServer::onKotlinStubsChanged,
			)
		EventBus.getDefault().register(coordinator)
		session.value = Session(scope, coordinator, kotlinServer)
	}

	/** Drops unfinished work; opening the project again finds what is missing. */
	@Synchronized
	fun stop() {
		val stopped = session.value ?: return
		session.value = null
		EventBus.getDefault().unregister(stopped.coordinator)
		stopped.scope.cancel()
	}

	/** See [KotlinStubCoordinator.saveBatch]. Runs [block] all the same when the service is stopped. */
	suspend fun <T> saveBatch(block: suspend ((File) -> Unit) -> T): T {
		val coordinator = session.value?.coordinator ?: return block {}
		return coordinator.saveBatch(block)
	}
}
