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
@file:Suppress("ktlint")

package dev.mutwakil.androidide.services.builder

import dev.mutwakil.androidide.plugins.manager.services.IdeBuildServiceImpl
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.text.TextUtils
import androidx.core.app.NotificationManagerCompat
import com.blankj.utilcode.util.ResourceUtils
import com.blankj.utilcode.util.ZipUtils
import dev.mutwakil.androidide.BuildConfig
import dev.mutwakil.androidide.R.*
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.managers.ToolsManager
import dev.mutwakil.androidide.preferences.internal.BuildPreferences
import dev.mutwakil.androidide.preferences.internal.DevOpsPreferences
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.projects.builder.BuildService
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.services.ToolingServerNotStartedException
import dev.mutwakil.androidide.services.builder.ToolingServerRunner.OnServerStartListener
import dev.mutwakil.androidide.tasks.ifCancelledOrInterrupted
import dev.mutwakil.androidide.tasks.runOnUiThread
import dev.mutwakil.androidide.tooling.api.ForwardingToolingApiClient
import dev.mutwakil.androidide.tooling.api.IToolingApiClient
import dev.mutwakil.androidide.tooling.api.IToolingApiServer
import dev.mutwakil.androidide.tooling.api.LogSenderConfig.PROPERTY_LOGSENDER_ENABLED
import dev.mutwakil.androidide.tooling.api.messages.InitializeProjectParams
import dev.mutwakil.androidide.tooling.api.messages.LogMessageParams
import dev.mutwakil.androidide.tooling.api.messages.TaskExecutionMessage
import dev.mutwakil.androidide.tooling.api.messages.result.BuildCancellationRequestResult
import dev.mutwakil.androidide.tooling.api.messages.result.BuildInfo
import dev.mutwakil.androidide.tooling.api.messages.result.BuildResult
import dev.mutwakil.androidide.tooling.api.messages.result.GradleWrapperCheckResult
import dev.mutwakil.androidide.tooling.api.messages.result.InitializeResult
import dev.mutwakil.androidide.tooling.api.messages.result.TaskExecutionResult
import dev.mutwakil.androidide.tooling.api.messages.result.TaskExecutionResult.Failure.BUILD_IN_PROGRESS
import dev.mutwakil.androidide.tooling.api.models.ToolingServerMetadata
import dev.mutwakil.androidide.tooling.events.ProgressEvent
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.eventbus.events.BuildCompletedEvent
import dev.mutwakil.androidide.eventbus.events.BuildStartedEvent
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory
import kotlinx.coroutines.cancel
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Objects
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.greenrobot.eventbus.EventBus
import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import dev.mutwakil.androidide.tooling.api.messages.BuildId
import java.util.UUID
import dev.mutwakil.androidide.tooling.api.messages.BuildRunType
import dev.mutwakil.androidide.tooling.api.messages.ClientGradleBuildConfig
import dev.mutwakil.androidide.tooling.api.messages.GradleBuildParams
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isGradleAutoTuneEnabled

/**
 * A foreground service that handles interaction with the Gradle Tooling API.
 *
 * @author Akash Yadav
 */
class GradleBuildService : Service(), BuildService, IToolingApiClient,
ToolingServerRunner.Observer {

private var mBinder: GradleServiceBinder? = null
private var isToolingServerStarted = false
// Atomic: two callers may race for the slot, and Quick Build's pre-check reads it cross-thread.
private val buildSlot = AtomicBoolean(false)
override val isBuildInProgress: Boolean
		get() = buildSlot.get()

/**
* We do not provide direct access to GradleBuildService instance to the Tooling API launcher as
* it may cause memory leaks. Instead, we create another client object which forwards all calls to
* us. So, when the service is destroyed, we release the reference to the service from this
* client.
*/
@Suppress("ktlint:standard:backing-property-naming")
private var _toolingApiClient: ForwardingToolingApiClient? = null
private var toolingServerRunner: ToolingServerRunner? = null

/**
	 * The Gradle daemon's pid, or `null` when no daemon is known to be running.
	 *
	 * Remembered here and not merely forwarded, because the listener is an activity. A daemon is
	 * reported once, when a build spawns it, and then outlives that build; an activity recreated
	 * after that -- a rotation, a font-scale change -- gets a listener that hears about new daemons
	 * only, so its memory chart silently loses the largest of the three processes. It reads this
	 * instead. See [onGradleDaemonStarted].
	 *
	 * Volatile because the two ends are on different threads: the tooling API's client callbacks
	 * write it on the RPC reader thread, and [ProjectHandlerActivity] reads it on the main thread
	 * while binding. Without it a recreated activity can read a stale `null` and quietly leave the
	 * daemon off the chart -- the very failure this field exists to prevent.
	 */
	@Volatile
	var gradleDaemonPid: Int? = null
		private set

	/**
	 * The tooling server's pid, or `null` while no started server has one.
	 *
	 * Same reason as [gradleDaemonPid]: [startToolingServer] reports the pid to whoever asked for
	 * the start, so an activity that finds the server already up never hears it.
	 */
	val toolingServerPid: Int?
		get() = toolingServerRunner?.takeIf { it.isStarted }?.pid
private var outputReaderJob: Job? = null
private var notificationManager: NotificationManager? = null
private var server: IToolingApiServer? = null
private var eventListener: EventListener? = null
private val buildSessionId = UUID.randomUUID().toString()
	private val buildId = AtomicLong(0)

	@Volatile
	private var tuningConfig: GradleTuningConfig? = null

private val buildServiceScope = CoroutineScope(
	Dispatchers.Default + CoroutineName("GradleBuildService"))

private val isGradleWrapperAvailable: Boolean
	get() {
	val projectManager = ProjectManagerImpl.getInstance()
	val projectDir = projectManager.projectDirPath
	if (TextUtils.isEmpty(projectDir)) {
		return false
	}

	val projectRoot = Objects.requireNonNull(projectManager.projectDir)
	if (!projectRoot.exists()) {
		return false
	}

	val gradlew = File(projectRoot, "gradlew")
	val gradleWrapperJar = File(projectRoot, "gradle/wrapper/gradle-wrapper.jar")
	val gradleWrapperProps = File(projectRoot, "gradle/wrapper/gradle-wrapper.properties")
	return gradlew.exists() && gradleWrapperJar.exists() && gradleWrapperProps.exists()
	}

	private fun getBuildType(tasks: List<String>): String =
		tasks.firstOrNull()?.let { task ->
			when {
				task.contains("assembleDebug") -> "debug"
				task.contains("assembleRelease") -> "release"
				task.contains("clean") -> "clean"
				task.contains("build") -> "build"
				else -> "custom"
			}
		} ?: "unknown"

	override var currentBuildId: BuildId? = null
		private set

	override fun nextBuildId(runType: BuildRunType): BuildId =
		BuildId(
			buildSessionId = buildSessionId,
			buildId = buildId.incrementAndGet(),
			runType = runType,
		)

companion object {

@VisibleForTesting
		internal fun wrap(listener: EventListener?): EventListener? =
			if (listener == null) {
				null
			} else {
				object : EventListener {
					override fun prepareBuild(buildInfo: BuildInfo) {
						runOnUiThread { listener.prepareBuild(buildInfo) }
					}

					override fun onBuildSuccessful(tasks: List<String?>) {
						runOnUiThread { listener.onBuildSuccessful(tasks) }
					}

					override fun onGradleDaemonStarted(pid: Int) {
						runOnUiThread { listener.onGradleDaemonStarted(pid) }
					}

					override fun onGradleDaemonExited(pid: Int) {
						runOnUiThread { listener.onGradleDaemonExited(pid) }
					}

					override fun onProgressEvent(event: ProgressEvent) {
						runOnUiThread { listener.onProgressEvent(event) }
					}

					override fun onBuildFailed(
						tasks: List<String?>,
						failure: TaskExecutionResult.Failure?,
					) {
						runOnUiThread { listener.onBuildFailed(tasks, failure) }
					}

					override fun onOutput(line: String?) {
						runOnUiThread { listener.onOutput(line) }
					}
				}
			}

	private val log = LoggerFactory.getLogger(GradleBuildService::class.java)
	private val NOTIFICATION_ID = R.string.app_name
	private val SERVER_System_err = LoggerFactory.getLogger("ToolingApiErrorStream")
}

override fun onCreate() {
	notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
	showNotification(getString(R.string.build_status_idle), false)
	Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, this)
}

override fun isToolingServerStarted(): Boolean {
	return isToolingServerStarted && server != null
}

private fun showNotification(message: String,
	@Suppress("SameParameterValue") isProgress: Boolean) {
	log.info("Showing notification to user...")
	createNotificationChannels()
	startForeground(NOTIFICATION_ID, buildNotification(message, isProgress))
}

private fun createNotificationChannels() {
	val buildNotificationChannel = NotificationChannel(
	BaseApplication.NOTIFICATION_GRADLE_BUILD_SERVICE,
	getString(string.title_gradle_service_notification_channel),
	NotificationManager.IMPORTANCE_LOW)
	NotificationManagerCompat.from(this)
	.createNotificationChannel(buildNotificationChannel)
}

private fun buildNotification(message: String, isProgress: Boolean): Notification {
	val ticker = getString(R.string.title_gradle_service_notification_ticker)
	val title = getString(R.string.title_gradle_service_notification)
	val launch = packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID)
	val intent = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT)
	val builder = Notification.Builder(this, BaseApplication.NOTIFICATION_GRADLE_BUILD_SERVICE)
	.setSmallIcon(R.drawable.ic_launcher_notification).setTicker(ticker)
	.setWhen(System.currentTimeMillis()).setContentTitle(title).setContentText(message)
	.setContentIntent(intent)

	// Checking whether to add a ProgressBar to the notification
	if (isProgress) {
	// Add ProgressBar to Notification
	builder.setProgress(100, 0, true)
	}
	return builder.build()
}

override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
	// No point in restarting the service if it really gets killed.
	return START_NOT_STICKY
}

override fun onDestroy() {
	buildServiceScope.cancel()
	mBinder?.release()
	mBinder = null

	log.info("Service is being destroyed. Dismissing the shown notification...")
	notificationManager!!.cancel(NOTIFICATION_ID)

	val lookup = Lookup.getDefault()
	lookup.unregister(BuildService.KEY_BUILD_SERVICE)

	server?.also { server ->
	try {
		log.info("Shutting down Tooling API server...")
		// send the shutdown request but do not wait for the server to respond
		// the service should not block the onDestroy call in order to avoid timeouts
		// the tooling server must release resources and exit automatically
		IDEApplication.instance.coroutineScope.launch(Dispatchers.IO) {
					// This might result in an `IOException: stream closed` if the tooling server
					// process exited before we had a chance to send the shutdown request. Since
					// the server exits before we have a chance to communicate with it, the
					// OutputStream we use to send the request is closed as well, resulting in the
					// IOException.
					runCatching { server.shutdown().await() }
						.onFailure { err ->
							val actualCause = err.cause ?: err
							val message = actualCause.message?.lowercase() ?: ""
							if (message.contains("stream closed") || message.contains("broken pipe")) {
								log.error("Tooling API server stream closed during shutdown (expected)")
							} else {
								// log if the error is not due to the stream being closed
								log.error("Failed to shutdown Tooling API server", err)
							}
						}
					}
	} catch (e: Throwable) {
		log.error("Failed to shutdown Tooling API server", e)
	}
	}

	log.debug("Cancelling tooling server runner...")
	toolingServerRunner?.release()
	toolingServerRunner = null

	_toolingApiClient?.client = null
	_toolingApiClient = null
	isToolingServerStarted = false
}

override fun onBind(intent: Intent): IBinder? {
	if (mBinder == null) {
	mBinder = GradleServiceBinder(this)
	}
	return mBinder
}

override fun onListenerStarted(
	server: IToolingApiServer,
	errorStream: InputStream
) {
	startServerOutputReader(errorStream)
		.invokeOnCompletion { err ->
				log.info("tooling API server reader stopped: ${err?.message ?: "OK"}", err)
				outputReaderJob = null
			}

	this.server = server
	isToolingServerStarted = true
}

override fun onServerExited(exitCode: Int) {
	log.warn("Tooling API process terminated with exit code: {}", exitCode)
	stopForeground(STOP_FOREGROUND_REMOVE)
}

override fun getClient(): IToolingApiClient {
	if (_toolingApiClient == null) {
	_toolingApiClient = ForwardingToolingApiClient(this)
	}
	return _toolingApiClient!!
}

override fun logMessage(params: LogMessageParams) {
	val logger = LoggerFactory.getLogger(params.tag)
	when (params.level) {
	'D' -> logger.debug(params.message)
	'W' -> logger.warn(params.message)
	'E' -> logger.error(params.message)
	'I' -> logger.info(params.message)

	else -> logger.trace(params.message)
	}
}

override fun logOutput(line: String) {
	eventListener?.onOutput(line)
	IdeBuildServiceImpl.getInstance().onBuildOutput(line)
}

override fun prepareBuild(buildInfo: BuildInfo): CompletableFuture<ClientGradleBuildConfig> =
		CompletableFuture.supplyAsync {
	updateNotification(getString(R.string.build_status_in_progress), true)

	val projectPath = ProjectManagerImpl.getInstance().projectDirPath ?: "unknown"
			val buildType = getBuildType(buildInfo.tasks)
				val currentTuningConfig = tuningConfig
			var newTuningConfig: GradleTuningConfig? = null
			val extraArgs = getGradleExtraArgs()
			val coreLimit = BuildCpuCores.limit()

			var buildParams =
				if (isGradleAutoTuneEnabled) {
					runCatching {
						newTuningConfig =
							GradleBuildTuner.autoTune(
								device = DeviceInfo.buildDeviceProfile(applicationContext),
								build = BuildProfile(isDebugBuild = buildType == "debug"),
								previousConfig = currentTuningConfig,
								buildId = buildInfo.buildId,
							)

						tuningConfig = newTuningConfig
						GradleBuildTuner
							.toGradleBuildParams(tuningConfig = BuildCpuCores.capTuning(newTuningConfig, coreLimit))
							.run {
								copy(gradleArgs = gradleArgs + extraArgs)
							}
					}.onFailure { err ->
						log.error("Failed to auto-tune Gradle build", err)
					}.getOrDefault(null)
				} else {
					null
				}

			if (buildParams == null) {
				buildParams = GradleBuildParams(gradleArgs = extraArgs + BuildCpuCores.untunedArgs(coreLimit))
			}

			currentBuildId = buildInfo.buildId
			EventBus.getDefault().post(BuildStartedEvent(buildInfo))
			eventListener?.prepareBuild(buildInfo)

			return@supplyAsync ClientGradleBuildConfig(
				buildParams = buildParams,
			)
}

override fun onGradleDaemonStarted(pid: Int) {
		log.info("Gradle daemon started: pid {}", pid)
		gradleDaemonPid = pid
		eventListener?.onGradleDaemonStarted(pid)
	}

	override fun onGradleDaemonExited(pid: Int) {
		log.info("Gradle daemon exited: pid {}", pid)
		if (gradleDaemonPid == pid) {
			gradleDaemonPid = null
		}
		eventListener?.onGradleDaemonExited(pid)
	}

override fun onBuildSuccessful(result: BuildResult) {
	updateNotification(getString(R.string.build_status_sucess), false)
	dispatchBuildResult(result,true)
	eventListener?.onBuildSuccessful(result.tasks)
}

	/**
	 * What the notification in the shade says about a build that did not succeed.
	 *
	 * Extracted so it can be asserted: [onBuildFailed] needs a live service before it reaches this
	 * point, which is the same reason [EditorBuildEventListener] separates its own two decisions.
	 * Without a test here, deleting the cancelled arm left every test green while a build the user
	 * stopped went back to saying "Build failed" in the shade.
	 */
	@VisibleForTesting
	internal fun notificationStatusFor(failure: TaskExecutionResult.Failure?): Int =
		if (failure == TaskExecutionResult.Failure.BUILD_CANCELLED) {
			R.string.info_build_cancelled
		} else {
			R.string.build_status_failed
		}

override fun onBuildFailed(result: BuildResult) {
		// The notification too, not only what reaches the listener: a build the user stopped left
		// "Build failed" in the shade whatever the chart said (ADFA-5542).
		updateNotification(getString(notificationStatusFor(result.failure)), false)
	dispatchBuildResult(result,false)
	eventListener?.onBuildFailed(result.tasks, result.failure)
}

private fun dispatchBuildResult(result: BuildResult,isSuccess: Boolean){
	currentBuildId = null
	// Before the event, whose subscribers wait for the indexing this requests. It only launches the work.
	ProjectManagerImpl.getInstance().indexingServiceManager.onBuildCompleted()
	EventBus.getDefault().post(BuildCompletedEvent(result = result))
}

override fun onProgressEvent(event: ProgressEvent) {
	eventListener?.onProgressEvent(event)
}

private fun getGradleExtraArgs(): List<String> {
	val extraArgs = ArrayList<String>()
	extraArgs.add("--init-script")
	extraArgs.add(Environment.INIT_SCRIPT.absolutePath)

	// Override AAPT2 binary
	// The one downloaded from Maven is not built for Android
	extraArgs.add("-Pandroid.aapt2FromMavenOverride=" + Environment.AAPT2.absolutePath)
	extraArgs.add("-P${PROPERTY_LOGSENDER_ENABLED}=${DevOpsPreferences.logsenderEnabled}")
	if (BuildPreferences.isStacktraceEnabled) {
	extraArgs.add("--stacktrace")
	}
	if (BuildPreferences.isInfoEnabled) {
	extraArgs.add("--info")
	}
	if (BuildPreferences.isDebugEnabled) {
	extraArgs.add("--debug")
	}
	if (BuildPreferences.isScanEnabled) {
	extraArgs.add("--scan")
	}
	if (BuildPreferences.isWarningModeAllEnabled) {
	extraArgs.add("--warning-mode")
	extraArgs.add("all")
	}
	if (BuildPreferences.isBuildCacheEnabled) {
	extraArgs.add("--build-cache")
	}
	if (BuildPreferences.isOfflineEnabled) {
	extraArgs.add("--offline")
	}
	return extraArgs
}

override fun checkGradleWrapperAvailability(): CompletableFuture<GradleWrapperCheckResult> {
	return if (isGradleWrapperAvailable) CompletableFuture.completedFuture(
	GradleWrapperCheckResult(true)) else installWrapper()
}

internal fun setServerListener(listener: OnServerStartListener?) {
	if (toolingServerRunner != null) {
	toolingServerRunner!!.setListener(listener)
	}
}

private fun installWrapper(): CompletableFuture<GradleWrapperCheckResult> {
	eventListener?.also { eventListener ->
	eventListener.onOutput("-------------------- NOTE --------------------")
	eventListener.onOutput(getString(R.string.msg_installing_gradlew))
	eventListener.onOutput("----------------------------------------------")
	}
	return CompletableFuture.supplyAsync { doInstallWrapper() }
}

private fun doInstallWrapper(): GradleWrapperCheckResult {
	val extracted = File(Environment.TMP_DIR, "gradle-wrapper.zip")
	if (!ResourceUtils.copyFileFromAssets(ToolsManager.getCommonAsset("gradle-wrapper.zip"),
		extracted.absolutePath)
	) {
	log.error("Unable to extract gradle-plugin.zip from IDE resources.")
	return GradleWrapperCheckResult(false)
	}
	try {
	val projectDir = ProjectManagerImpl.getInstance().projectDir
	val files = ZipUtils.unzipFile(extracted, projectDir)
	if (files != null && files.isNotEmpty()) {
		return GradleWrapperCheckResult(true)
	}
	} catch (e: IOException) {
	log.error("An error occurred while extracting Gradle wrapper", e)
	}
	return GradleWrapperCheckResult(false)
}

private fun updateNotification(message: String, isProgress: Boolean) {
	runOnUiThread { doUpdateNotification(message, isProgress) }
}

private fun doUpdateNotification(message: String, isProgress: Boolean) {
	(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID,
	buildNotification(message, isProgress))
}

override fun metadata(): CompletableFuture<ToolingServerMetadata> {
	checkServerStarted()
	return server!!.metadata()
}

override fun initializeProject(
	params: InitializeProjectParams): CompletableFuture<InitializeResult> {
	checkServerStarted()
	Objects.requireNonNull(params)
	return performBuildTasks(refused = InitializeResult.Failure(BUILD_IN_PROGRESS)) { server!!.initialize(params) }
}

override fun executeTasks(tasks: List<String>): CompletableFuture<TaskExecutionResult> =
		executeTasks(
			message =
				TaskExecutionMessage(
					tasks = tasks,
					buildId = nextBuildId(BuildRunType.TaskRun),
				),
		)

override fun executeTasks(message: TaskExecutionMessage): CompletableFuture<TaskExecutionResult> {
	checkServerStarted()
	return performBuildTasks(refused = TaskExecutionResult(false, BUILD_IN_PROGRESS)) {
				server!!.executeTasks(message)
			}
}

override fun cancelCurrentBuild(): CompletableFuture<BuildCancellationRequestResult> {
	checkServerStarted()
	return server!!.cancelCurrentBuild()
}

private fun <T> performBuildTasks(
		refused: T,
		dispatch: () -> CompletableFuture<T>,
): CompletableFuture<T> {
		// Claimed before the request is sent and released only by the build that claimed it, so a
		// refused request can neither reach the tooling server nor free another build's slot.
		if (!buildSlot.compareAndSet(false, true)) {
			logBuildInProgress()
			// Not null: markBuildAsFinished turns a failed build into null, and callers must tell a
			// build that never started from one that failed.
			return CompletableFuture.completedFuture(refused)
		}
		val future =
			try {
				dispatch()
			} catch (e: Throwable) {
				buildSlot.set(false)
				throw e
			}
	return CompletableFuture
			.runAsync { ensureTmpdir() }
			.handleAsync { _, _ ->
	try {
		return@handleAsync future.get()
	} catch (e: Throwable) {
		throw CompletionException(e)
	}
	}.handle(this::markBuildAsFinished)
}

@Throws(ToolingServerNotStartedException::class)
private fun checkServerStarted() {
	if (!isToolingServerStarted()) {
	throw ToolingServerNotStartedException()
	}
}

private fun ensureTmpdir() {
	Environment.mkdirIfNotExists(Environment.TMP_DIR)
}

private fun logBuildInProgress() {
	log.warn("A build is already in progress!")
}

@Suppress("UNUSED_PARAMETER")
private fun <T> markBuildAsFinished(result: T, throwable: Throwable?): T {
	buildSlot.set(false)
	return result
}

internal fun startToolingServer(listener: OnServerStartListener?) {
	if (toolingServerRunner?.isStarted != true) {
	val envs = TermuxShellEnvironment().getEnvironment(this, false)
	toolingServerRunner = ToolingServerRunner(listener, this).also { it.startAsync(envs) }
	return
	}

	if (toolingServerRunner!!.isStarted && listener != null) {
	listener.onServerStarted(toolingServerRunner!!.pid!!)
	} else {
	setServerListener(listener)
	}
}

fun setEventListener(eventListener: EventListener?): GradleBuildService {
	if (eventListener == null) {
	this.eventListener = null
	return this
	}
	this.eventListener = wrap(eventListener)
	return this
}

private fun startServerOutputReader(input: InputStream): Job {
		outputReaderJob?.let { job ->
			if (job.isActive) {
				return job
			}
		}

		return buildServiceScope
			.launch(
				Dispatchers.IO + CoroutineName("ToolingServerErrorReader"),
			) {
				val reader = input.bufferedReader()
				try {
					reader.forEachLine { line ->
						SERVER_System_err.debug(line)
						if (!isActive) throw CancellationException()
					}
				} catch (e: Throwable) {
					e.ifCancelledOrInterrupted(suppress = true) {
						// will be suppressed
						return@launch
					}

					// log the error and fail silently
					log.error("Failed to read tooling server output", e)
				}
			}.also { job ->
				outputReaderJob = job
			}
}

/**
* Handles events received from a Gradle build.
*/
interface EventListener {

	/**
	 * Called just before a build is started.
	 *
	 * @param buildInfo The information about the build to be executed.
	 * @see IToolingApiClient.prepareBuild
	 */
	fun prepareBuild(buildInfo: BuildInfo)

	/**
	 * Called when a build is successful.
	 *
	 * @param tasks The tasks that were run.
	 * @see IToolingApiClient.onBuildSuccessful
	 */
	fun onBuildSuccessful(tasks: List<String?>)

	/**
		 * Called when the Gradle daemon has been identified by the tooling server.
		 *
		 * Defaulted, because a daemon is only of interest to a listener that plots it and every
		 * other implementer would otherwise gain two empty methods.
		 *
		 * @param pid The process id of the Gradle daemon.
		 * @see IToolingApiClient.onGradleDaemonStarted
		 */
		fun onGradleDaemonStarted(pid: Int)

		/**
		 * Called when the Gradle daemon has exited.
		 *
		 * @param pid The process id of the daemon that exited.
		 * @see IToolingApiClient.onGradleDaemonExited
		 */
		fun onGradleDaemonExited(pid: Int)

	/**
	 * Called when a progress event is received from the Tooling API server.
	 *
	 * @param event The event model describing the event.
	 */
	fun onProgressEvent(event: ProgressEvent)

	/**
	 * Called when a build fails.
	 *
	 * @param tasks The tasks that were run.
	 * @see IToolingApiClient.onBuildFailed
	 */
	fun onBuildFailed(
			tasks: List<String?>,
			failure: TaskExecutionResult.Failure?,
		)

	/**
	 * Called when the output line is received.
	 *
	 * @param line The line of the build output.
	 */
	fun onOutput(line: String?)
}
}
