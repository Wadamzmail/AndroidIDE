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
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinitionFinder
import dev.mutwakil.androidide.lsp.kotlin.KotlinLanguageServer
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.greenrobot.eventbus.EventBus
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/**
 * Connects the [KotlinStubCoordinator] to the language servers of the open project, for as long as
 * they run. Started and stopped with them by `LspHandler`.
 */
object KotlinStubService {
	private class Session(
		val scope: CoroutineScope,
		val coordinator: KotlinStubCoordinator,
		val kotlinServer: KotlinLanguageServer,
		val javaServer: JavaLanguageServer,
	)

	private val SHOW_AFTER = 500.milliseconds

	private val session = MutableStateFlow<Session?>(null)

	/**
	 * The progress to show for the open project's stubs, whichever project that is.
	 *
	 * A run shorter than [SHOW_AFTER] stays idle here: saving one file takes a moment, and the editor's
	 * status would flash on every save.
	 */
	val progress: Flow<KotlinStubProgress> = progressOf(session.map { it?.coordinator?.progress })

	@OptIn(ExperimentalCoroutinesApi::class)
	internal fun progressOf(current: Flow<Flow<KotlinStubProgress>?>): Flow<KotlinStubProgress> =
		current
			.flatMapLatest { progress ->
				val source = progress ?: flowOf(KotlinStubProgress())
				source.map { it.isActive }.distinctUntilChanged().flatMapLatest { isActive ->
					if (!isActive) {
						flowOf(KotlinStubProgress())
					} else {
						flow {
							delay(SHOW_AFTER)
							emitAll(source)
						}
					}
				}
			}.distinctUntilChanged()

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
				awaitIndexed = { ProjectManagerImpl.getInstance().currentIndexingServiceManager?.awaitIndexed() },
				generate = { file -> kotlinServer.generateJavaStubs(file.toPath()) },
				onStubsChanged = javaServer::onKotlinStubsChanged,
			)
		EventBus.getDefault().register(coordinator)
		javaServer.kotlinDefinitionFinder =
			KotlinDefinitionFinder { (stub, declaration), cancelChecker, isExact ->
				coordinator.sourcesOf(stub.toFile()).firstNotNullOfOrNull { source ->
					kotlinServer.findJavaDeclaration(source.toPath(), declaration, cancelChecker, isExact)
				}
			}
		javaServer.kotlinHover = kotlinServer::hover
		session.value = Session(scope, coordinator, kotlinServer, javaServer)
	}

	/** Drops unfinished work; opening the project again finds what is missing. */
	@Synchronized
	fun stop() {
		val stopped = session.value ?: return
		session.value = null
		stopped.javaServer.kotlinDefinitionFinder = null
		stopped.javaServer.kotlinHover = null
		EventBus.getDefault().unregister(stopped.coordinator)
		stopped.scope.cancel()
	}

	/** See [KotlinStubCoordinator.saveBatch]. Runs [block] all the same when the service is stopped. */
	suspend fun <T> saveBatch(block: suspend ((File) -> Unit) -> T): T {
		val coordinator = session.value?.coordinator ?: return block {}
		return coordinator.saveBatch(block)
	}
}
