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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package dev.mutwakil.androidide.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.Observer
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.itsaky.androidide.treesitter.TreeSitter
import com.topjohnwu.superuser.Shell
import dev.mutwakil.androidide.BuildConfig
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.commands.CommandRegistry
import dev.mutwakil.androidide.commands.IdeCommands
import dev.mutwakil.androidide.di.coreModule
import dev.mutwakil.androidide.di.pluginModule
import dev.mutwakil.androidide.plugins.manager.core.PluginManager
import dev.mutwakil.androidide.preferences.internal.StatPreferences
import dev.mutwakil.androidide.stats.AndroidIDEStats
import dev.mutwakil.androidide.stats.StatUploadWorker
import dev.mutwakil.androidide.utils.RecyclableObjectPool
import dev.mutwakil.androidide.utils.VMUtils
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashInfo
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.utils.isAtLeastR
import dev.mutwakil.androidide.utils.isTestMode
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.lsposed.hiddenapibypass.HiddenApiBypass
import org.slf4j.LoggerFactory
import java.io.File
import java.lang.Thread.UncaughtExceptionHandler
import java.time.Duration

const val EXIT_CODE_CRASH = 1

class IDEApplication :
	BaseApplication(),
	Configuration.Provider {
	val coroutineScope = MainScope() + CoroutineName("ApplicationScope")

	internal var uncaughtExceptionHandler: UncaughtExceptionHandler? = null
	private var currentActivity: Activity? = null

	private val deviceUnlockReceiver =
		object : BroadcastReceiver() {
			override fun onReceive(
				context: Context?,
				intent: Intent?,
			) {
				if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
					runCatching { unregisterReceiver(this) }
					coroutineScope.launch(Dispatchers.Default) {
						logger.info("Device unlocked! Loading all components...")
						CredentialProtectedApplicationLoader.load(this@IDEApplication)
					}
				}
			}
		}

	companion object {
		private val logger = LoggerFactory.getLogger(IDEApplication::class.java)

		/** The plugin system, or `null` until credential protected storage is loaded. */
		@JvmStatic
		fun getPluginManager(): PluginManager? = CredentialProtectedApplicationLoader.pluginManager

		@JvmStatic
		@SuppressLint("StaticFieldLeak")
		lateinit var instance: IDEApplication
			private set

		init {
			@Suppress("Deprecation")
			Shell.setDefaultBuilder(
				Shell.Builder
					.create()
					.setFlags(Shell.FLAG_REDIRECT_STDERR),
			)

			HiddenApiBypass.setHiddenApiExemptions("")

			if (!VMUtils.isJvm && !isTestMode()) {
				try {
					TreeSitter.loadLibrary()
				} catch (e: UnsatisfiedLinkError) {
					logger.warn("Failed to load native libraries", e)
				}
			}

			RecyclableObjectPool.DEBUG = BuildConfig.DEBUG
		}

		/**
		 * [Context.getFilesDir] does a real disk check (`File.exists()`) on every call, not just
		 * the first - callers on the main thread (e.g. Koin's [pluginModule] resolving on first
		 * navigation to the Add-ons Manager) trip StrictMode's DiskReadViolation. Cache it once,
		 * off-main, before Koin starts (see the `onCreate()` warmup) so later reads are a plain
		 * field access instead of a syscall, and pluginModule/templateModule can never be the
		 * first to trigger the underlying disk read.
		 */
		@JvmStatic
		val cachedFilesDir: File by lazy { instance.filesDir }
	}

	private fun trackForegroundActivity() {
		registerActivityLifecycleCallbacks(
			object : ActivityLifecycleCallbacks {
				override fun onActivityResumed(activity: Activity) = setCurrentActivity(activity)

				override fun onActivityPaused(activity: Activity) {
					// Kept while merely paused, so a plugin's dialog still has a host.
					if (activity.isFinishing && currentActivity === activity) setCurrentActivity(null)
				}

				override fun onActivityDestroyed(activity: Activity) {
					if (currentActivity === activity) setCurrentActivity(null)
				}

				override fun onActivityCreated(
					activity: Activity,
					savedInstanceState: Bundle?,
				) = Unit

				override fun onActivityStarted(activity: Activity) = Unit

				override fun onActivityStopped(activity: Activity) = Unit

				override fun onActivitySaveInstanceState(
					activity: Activity,
					outState: Bundle,
				) = Unit
			},
		)
	}

	/**
	 * Gets the current active activity from AndroidIDE.
	 * This method should return the currently visible activity.
	 */
	fun getCurrentActiveActivity(): Activity? = currentActivity

	/**
	 * Called by activities when they become active/visible.
	 * This is used for plugin UI service integration.
	 */
	fun setCurrentActivity(activity: Activity?) {
		this.currentActivity = activity
		logger.debug("Current activity set to: ${activity?.javaClass?.simpleName}")
	}

	@OptIn(DelicateCoroutinesApi::class)
	override fun onCreate() {
		instance = this
		uncaughtExceptionHandler = Thread.getDefaultUncaughtExceptionHandler()
		Thread.setDefaultUncaughtExceptionHandler(::handleUncaughtException)

		super.onCreate()
		trackForegroundActivity()
		// Before any activity exists, so Samsung's shared clipboard manager
		// holds the Application (ADFA-7464).
		SamsungClipboardLeakFix.apply(this)

		// @devs: looking to initialize a component at application startup?
		// first, decide whether the component you want to initialize can be
		// run in direct boot mode or not. If it can run in direct boot mode,
		// you can do the initialization in DeviceProtectedApplicationLoader.
		// Otherwise, you must do it in CredentialProtectedApplicationLoader.
		//
		// Components initialized in CredentialProtectedApplicationLoader may
		// not be initialized right away. This happens when the user reboots
		// their device but has not unlocked yet.
		//
		// Pay extra attention to what goes in DeviceProtectedApplicationLoader.
		// In case any of the components fail to initialize there, it may lead
		// to ANRs when the IDE is launched after device reboot.
		// https://appdevforall.atlassian.net/browse/ADFA-2026
		// https://appdevforall-inc-9p.sentry.io/issues/6860179170/events/7177c576e7b3491c9e9746c76f806d37/

		// Warm cachedFilesDir on an IO thread before Koin starts, so pluginModule/templateModule
		// (resolved on the main thread on first navigation to the Add-ons Manager) can never
		// race the disk read - see cachedFilesDir's doc. The disk access itself runs off-main;
		// this only blocks onCreate() waiting for that fast, one-time result. Only safe when
		// credential-protected storage is already unlocked - instance.filesDir uses the default
		// (credential-protected) Context and throws during Direct Boot. When locked, the warmup
		// instead runs from CredentialProtectedApplicationLoader.load(), which only proceeds once
		// that storage is confirmed accessible.
		if (isUserUnlocked) {
			runCatching { runBlocking(Dispatchers.IO) { cachedFilesDir } }
				.onFailure { logger.warn("Failed to warm cachedFilesDir; first read will hit disk", it) }
		}

		ensureKoinStarted()
		IdeCommands.registerAll(this, CommandRegistry.instance, GlobalContext.get())

		coroutineScope.launch(Dispatchers.Default) {
			// load common stuff, which doesn't depend on access to
			// credential protected storage
			DeviceProtectedApplicationLoader.load(instance)

			// if we can access credential-protected storage, then initialize
			// other components right away, otherwise wait for the user to unlock
			// the device
			if (isUserUnlocked) {
				CredentialProtectedApplicationLoader.load(instance)
			} else {
				logger.info("Device in Direct Boot Mode: postponing initialization...")
				registerReceiver(deviceUnlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
				// Unlocked before the receiver was there. If it runs too, only one of the two loads.
				if (isUserUnlocked) CredentialProtectedApplicationLoader.load(instance)
			}
		}
	}

	override val workManagerConfiguration: Configuration
		get() = Configuration.Builder().build()

	private fun ensureKoinStarted() {
		runCatching { GlobalContext.get() }.getOrNull()?.let { return }
		startKoin {
			androidContext(this@IDEApplication)
			modules(coreModule, pluginModule)
		}
	}

	internal fun handleUncaughtException(
		thread: Thread,
		exception: Throwable,
	) {
		if (isNonFatalGcCleanupFailure(exception)) {
			logger.warn("Non-fatal: ZipFile GC cleanup failed with I/O error", exception)
			return
		}

		if (isFinalizerWatchdogTimeout(thread, exception)) {
			logger.warn("Non-fatal: FinalizerWatchdogDaemon timeout (suppressed crash)", exception)
			return
		}
		if (isUserUnlocked) {
			// we can access credential protected storage, delegate the job to
			// to advanced crash handler
			CredentialProtectedApplicationLoader.handleUncaughtException(thread, exception)
			return
		}

		// we can only access device-protected storage, and are not allowed
		// to show crash handler screen
		// delegate the job to the basic crash handler
		DeviceProtectedApplicationLoader.handleUncaughtException(thread, exception)
	}

	private fun isNonFatalGcCleanupFailure(exception: Throwable): Boolean {
		if (exception !is java.io.UncheckedIOException) return false
		return exception.stackTrace.any {
			it.className.contains("CleanableResource") ||
				it.className.contains("PhantomCleanable")
		}
	}

	private fun isFinalizerWatchdogTimeout(
		thread: Thread,
		exception: Throwable,
	): Boolean {
		if (exception !is java.util.concurrent.TimeoutException) return false
		return thread.name.contains("FinalizerWatchdogDaemon") ||
			exception.stackTrace.any { it.className.contains("Daemons\$FinalizerWatchdogDaemon") }
	}

	fun showChangelog() {
		val intent = Intent(Intent.ACTION_VIEW)
		var version = BuildInfo.VERSION_NAME_SIMPLE
		if (!version.startsWith('v')) {
			version = "v$version"
		}
		intent.data = Uri.parse("${BuildInfo.REPO_URL}/releases/tag/$version")
		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
		try {
			startActivity(intent)
		} catch (th: Throwable) {
			logger.error("Unable to start activity to show changelog", th)
			flashError("Unable to start activity")
		}
	}

	fun reportStatsIfNecessary() {
		if (!StatPreferences.statOptIn) {
			logger.info("Stat collection is disabled.")
			return
		}

		val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
		val request =
			PeriodicWorkRequestBuilder<StatUploadWorker>(Duration.ofHours(24))
				.setInputData(
					AndroidIDEStats.statData.toInputData(),
				).setConstraints(constraints)
				.addTag(StatUploadWorker.WORKER_WORK_NAME)
				.build()

		val workManager = WorkManager.getInstance(this)

		logger.info("reportStatsIfNecessary: Enqueuing StatUploadWorker...")
		val operation =
			workManager.enqueueUniquePeriodicWork(
				StatUploadWorker.WORKER_WORK_NAME,
				ExistingPeriodicWorkPolicy.UPDATE,
				request,
			)

		operation.state.observeForever(
			object : Observer<Operation.State> {
				override fun onChanged(value: Operation.State) {
					operation.state.removeObserver(this)
					logger.debug("reportStatsIfNecessary: WorkManager enqueue result: {}", value)
				}
			},
		)
	}

	fun cancelStatUploadWorker() {
		logger.info("Opted-out of stat collection. Cancelling StatUploadWorker if enqueued...")
		val operation =
			WorkManager
				.getInstance(this)
				.cancelUniqueWork(StatUploadWorker.WORKER_WORK_NAME)
		operation.state.observeForever(
			object : Observer<Operation.State> {
				override fun onChanged(value: Operation.State) {
					operation.state.removeObserver(this)
					logger.info("StatUploadWorker: Cancellation result state: {}", value)
				}
			},
		)
	}
}
