package dev.mutwakil.androidide.app

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.work.WorkManager
import com.blankj.utilcode.util.ThrowableUtils
import com.google.android.material.color.DynamicColors
import dev.mutwakil.androidide.activities.CrashHandlerActivity
import dev.mutwakil.androidide.activities.editor.IDELogcatReader
import dev.mutwakil.androidide.api.BuildOutputProvider
import dev.mutwakil.androidide.api.LogsProvider
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.eventbus.events.file.FileDeletionEvent
import dev.mutwakil.androidide.eventbus.events.plugin.PluginCrashedEvent
import dev.mutwakil.androidide.eventbus.events.preferences.PreferenceChangeEvent
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.lsp.PluginLanguageSupport
import dev.mutwakil.androidide.managers.ToolsManager
import dev.mutwakil.androidide.plugins.PluginLogger
import dev.mutwakil.androidide.plugins.base.PluginFragmentHelper
import dev.mutwakil.androidide.plugins.manager.core.PluginManager
import dev.mutwakil.androidide.plugins.manager.services.IdeBuildServiceImpl
import dev.mutwakil.androidide.plugins.manager.services.IdeLogServiceImpl
import dev.mutwakil.androidide.plugins.manager.services.IdeProjectManipulationServiceImpl
import dev.mutwakil.androidide.plugins.manager.services.IdeTerminalServiceImpl
import dev.mutwakil.androidide.preferences.internal.DevOpsPreferences
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import dev.mutwakil.androidide.preferences.internal.StatPreferences
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.builder.BuildService
import dev.mutwakil.androidide.resources.localization.LocaleProvider
import dev.mutwakil.androidide.ui.themes.IDETheme
import dev.mutwakil.androidide.ui.themes.IThemeManager
import dev.mutwakil.androidide.utils.EditorDecorationBridge
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.utils.FileUtil
import dev.mutwakil.androidide.utils.VMUtils
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * An [ApplicationLoader] which requires the credential protected storage
 * to be available initialization.
 *
 * Components that need to access the credential protected storage must be
 * initialized here.
 *
 * @author Akash Yadav
 */
internal object CredentialProtectedApplicationLoader : ApplicationLoader {
	private val logger = LoggerFactory.getLogger(CredentialProtectedApplicationLoader::class.java)

	private val _isLoaded = AtomicBoolean(false)
	private lateinit var application: IDEApplication

	var ideLogcatReader: IDELogcatReader? = null
		private set

	var pluginManager: PluginManager? = null
		private set

	val isLoaded: Boolean
		get() = _isLoaded.get()

	@OptIn(DelicateCoroutinesApi::class)
	override suspend fun load(app: IDEApplication) {
		if (isLoaded) {
			logger.warn("Attempt to perform multiple loads of the application. Ignoring.")
			return
		}

		logger.info("Loading credential protected storage context components...")

		if (!isCredentialStorageReady(app)) {
			logger.error("Credential protected storage is not ready. Skipping credential protected initialization.")
			return
		}

		// Storage is confirmed accessible here, so it's safe to warm IDEApplication.cachedFilesDir
		// now for devices that were still locked (Direct Boot) when onCreate() ran its own warmup.
		// by lazy caches the value, not a failure, so swallowing errors here just means the first
		// real read pays the syscall - it never poisons the cache or blocks the retry.
		runCatching { withContext(Dispatchers.IO) { IDEApplication.cachedFilesDir } }
			.onFailure { logger.warn("Failed to warm cachedFilesDir; first read will hit disk", it) }

		if (!_isLoaded.compareAndSet(false, true)) {
			// Another call already claimed initialization (e.g. a concurrent retry after
			// user unlock); avoid running the rest of this method twice.
			logger.warn("Attempt to perform multiple loads of the application. Ignoring.")
			return
		}
		application = app

		try {
			initializeWorkManagerSafely(app)

			Environment.init(app)

			if (!EventBus.getDefault().isRegistered(this)) {
				EventBus.getDefault().register(this)
			}

			// Load termux application
			TermuxApplicationLoader.load(app)

			withContext(Dispatchers.Main) {
				// On the main thread like onPrefChanged, which would else find no reader to stop in between.
				if (DevOpsPreferences.dumpLogs) startLogcatReader()

				AppCompatDelegate.setDefaultNightMode(GeneralPreferences.uiMode)

				if (IThemeManager.getInstance().getCurrentTheme() == IDETheme.MATERIAL_YOU) {
					DynamicColors.applyToActivitiesIfAvailable(app)
				}
			}

			initializePluginSystem()
			installPluginCrashLooperGuard()

			val schemesInit =
				app.coroutineScope.launch(Dispatchers.IO) {
					// color schemes are stored in files
					// initialize scheme provider on the IO dispatcher
					IDEColorSchemeProvider.init()
				}

			if (!VMUtils.isJvm || VMUtils.isInstrumentedTest) {
				ToolsManager.init(app) {
					// This has installed the color schemes that are new in this version of the app
					app.coroutineScope.launch(Dispatchers.IO) {
						schemesInit.join()
						IDEColorSchemeProvider.reloadIfUpdated()
					}
				}
			}
		} catch (e: Throwable) {
			// Un-claim the load on failure/cancellation so a later retry (e.g. after user
			// unlock) can attempt initialization again instead of being stuck "loaded" with
			// some components never actually initialized.
			_isLoaded.set(false)
			throw e
		}
	}

	private fun isCredentialStorageReady(app: IDEApplication): Boolean {
		val userManager = app.getSystemService(UserManager::class.java)

		if (!userManager.isUserUnlocked) return false

		val filesDir = app.filesDir
		val noBackupDir = app.noBackupFilesDir

		if (!filesDir.exists()) filesDir.mkdirs()
		if (!noBackupDir.exists()) noBackupDir.mkdirs()

		return filesDir.exists() &&
			filesDir.isDirectory &&
			noBackupDir.exists() &&
			noBackupDir.isDirectory
	}

	private fun initializeWorkManagerSafely(app: IDEApplication) {
		runCatching {
			WorkManager.getInstance(app)
		}.onFailure { error ->
			logger.error("Failed to get WorkManager instance after storage validation", error)
		}
	}

	fun handleUncaughtException(
		thread: Thread,
		exception: Throwable,
	) {
		val pluginId = findCrashedPlugin(exception)
		if (pluginId != null) {
			// A plugin's own crash must not take the IDE down.
			handlePluginCrash(pluginId, exception)
			return
		}

		writeException(exception)

		// schedule crash handler activity to be shown
		runCatching {
			val intent = Intent()
			intent.action = CrashHandlerActivity.REPORT_ACTION
			intent.putExtra(
				CrashHandlerActivity.TRACE_KEY,
				ThrowableUtils.getFullStackTrace(exception),
			)
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			IDEApplication.instance.startActivity(intent)
		}.onFailure { error ->
			logger.error("Unable to start crash handler activity", error)
		}

		// notify the original exception handler, if any
		IDEApplication.instance.uncaughtExceptionHandler?.uncaughtException(thread, exception)

		// finally, exit process
		exitProcess(EXIT_CODE_CRASH)
	}

	private fun findCrashedPlugin(exception: Throwable): String? =
		runCatching {
			pluginManager?.let { pm ->
				pm.crashTracker.findPluginForStackTrace(exception, pm.getLoadedPluginIds()) {
					pm.getClassLoaderForPluginId(it)
				}
			}
		}.getOrNull()

	/** Records a crash of [pluginId] (repeated crashes disable it) and tells the UI. */
	private fun handlePluginCrash(
		pluginId: String,
		exception: Throwable,
	) {
		runCatching {
			writeException(exception)

			val manager = pluginManager ?: return
			val result = manager.recordPluginCrash(pluginId)
			val wasDisabled = result is PluginManager.CrashResult.Disabled
			val crashCount =
				when (result) {
					is PluginManager.CrashResult.Recorded -> result.crashCount
					is PluginManager.CrashResult.Disabled -> manager.crashTracker.getCrashCount(pluginId)
				}

			EventBus.getDefault().post(
				PluginCrashedEvent(pluginId, result.pluginName, crashCount, wasDisabled, exception.stackTraceToString()),
			)
			logger.warn("Plugin crash handled without killing the process: {} (disabled={})", pluginId, wasDisabled)
		}.onFailure { e ->
			logger.error("Failed to handle the crash of plugin {}", pluginId, e)
		}
	}

	private var lastPluginCrashTime = 0L

	/** Keeps the main looper alive when the exception it threw belongs to a plugin. */
	private fun installPluginCrashLooperGuard() {
		Handler(Looper.getMainLooper()).post {
			while (true) {
				try {
					Looper.loop()
					break
				} catch (e: Throwable) {
					val pluginId = findCrashedPlugin(e)
					if (pluginId != null) {
						lastPluginCrashTime = System.currentTimeMillis()
						handlePluginCrash(pluginId, e)
					} else if (System.currentTimeMillis() - lastPluginCrashTime < COLLATERAL_CRASH_WINDOW_MS) {
						logger.warn("Suppressing collateral crash after a plugin crash: {}", e.message)
					} else {
						IDEApplication.instance.handleUncaughtException(Thread.currentThread(), e)
						break
					}
				}
			}
		}
	}

	@OptIn(DelicateCoroutinesApi::class)
	private fun initializePluginSystem() {
		try {
			val pluginLogger =
				object : PluginLogger {
					override val pluginId = "system"

					override fun debug(message: String) = logger.debug(message)

					override fun debug(
						message: String,
						error: Throwable,
					) = logger.debug(message, error)

					override fun info(message: String) = logger.info(message)

					override fun info(
						message: String,
						error: Throwable,
					) = logger.info(message, error)

					override fun warn(message: String) = logger.warn(message)

					override fun warn(
						message: String,
						error: Throwable,
					) = logger.warn(message, error)

					override fun error(message: String) = logger.error(message)

					override fun error(
						message: String,
						error: Throwable,
					) = logger.error(message, error)
				}

			val manager =
				PluginManager.getInstance(
					context = application,
					eventBus = EventBus.getDefault(),
					logger = pluginLogger,
				)
			pluginManager = manager
			manager.setLanguageContributionsListener(PluginLanguageSupport::refresh)
			manager.setActivityProvider { application.getCurrentActiveActivity() }
			setupBuildServiceProviders()
			IdeTerminalServiceImpl.setSessionLauncher(PluginTerminalLauncher { application.getCurrentActiveActivity() })
			setupProjectManipulationProviders()
			IdeLogServiceImpl.getInstance().setLogReader(LogsProvider::read)
			setupPluginInflationErrorHandler()

			GlobalScope.launch {
				try {
					manager.loadPlugins()
					EditorDecorationBridge.init()
					logger.info("Plugin system initialized")
				} catch (e: Exception) {
					logger.error("Failed to load plugins", e)
				}
			}
		} catch (e: Exception) {
			logger.error("Failed to initialize the plugin system", e)
		}
	}

	@OptIn(DelicateCoroutinesApi::class)
	private fun setupBuildServiceProviders() {
		val buildServiceImpl = IdeBuildServiceImpl.getInstance()

		buildServiceImpl.setRunAppProvider { callback ->
			PluginRunAppCoordinator.runApp(application.getCurrentActiveActivity(), callback)
		}

		buildServiceImpl.setGradleSyncProvider { callback ->
			GlobalScope.launch(Dispatchers.IO) {
				try {
					val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
					if (buildService == null) {
						callback.onComplete(false, "Build service not available")
						return@launch
					}

					val result = buildService.executeTasks(listOf("generateDebugSources")).get()
					if (result == null || !result.isSuccessful) {
						callback.onComplete(false, "Gradle sync failed: ${result?.failure ?: "Unknown error"}")
					} else {
						callback.onComplete(true, "Gradle sync completed")
					}
				} catch (e: Exception) {
					logger.error("Failed to sync Gradle", e)
					callback.onComplete(false, "Error: ${e.message}")
				}
			}
		}

		// The real log, or null. A status message would read as build output to the plugin.
		buildServiceImpl.setBuildOutputProvider {
			try {
				BuildOutputProvider.getBuildOutputContent()
			} catch (e: Exception) {
				logger.error("Failed to read build output", e)
				null
			}
		}
	}

	private fun setupProjectManipulationProviders() {
		IdeProjectManipulationServiceImpl.getInstance().setAddDependencyProvider { dependency, buildFilePath ->
			try {
				addImplementationDependency(File(buildFilePath), dependency)
			} catch (e: Exception) {
				logger.error("Error adding dependency", e)
				false
			}
		}

		IdeProjectManipulationServiceImpl.getInstance().setAddStringResourceProvider { name, value ->
			try {
				PluginProjectFiles.addStringResource(IProjectManager.getInstance().projectDir, name, value)
			} catch (e: Exception) {
				logger.error("Error adding string resource {}", name, e)
				false
			}
		}

		IdeProjectManipulationServiceImpl.getInstance().setDeleteFileProvider { path ->
			try {
				val file = PluginProjectFiles.resolveInside(IProjectManager.getInstance().projectDir, path)
				// only a single file or an empty directory, never a tree
				if (file != null && file.delete()) {
					EventBus.getDefault().post(FileDeletionEvent(file))
					true
				} else {
					false
				}
			} catch (e: Exception) {
				logger.error("Error deleting {}", path, e)
				false
			}
		}
	}

	/** Adds `implementation("...")` to the first `dependencies` block of [buildFile]. */
	private fun addImplementationDependency(
		buildFile: File,
		dependency: String,
	): Boolean {
		if (!buildFile.isFile) return false
		val content = buildFile.readText()
		if (content.contains(dependency)) return true

		val lines = content.split("\n").toMutableList()
		val start = lines.indexOfFirst { it.trimStart().startsWith("dependencies") }
		if (start == -1) return false
		var depth = 0
		for (i in start until lines.size) {
			depth += lines[i].count { it == '{' } - lines[i].count { it == '}' }
			if (depth == 0 && lines[i].contains('}')) {
				if (i == start) return false
				lines.add(i, "    implementation(\"$dependency\")")
				buildFile.writeText(lines.joinToString("\n"))
				return true
			}
		}
		return false
	}

	private fun setupPluginInflationErrorHandler() {
		PluginFragmentHelper.onPluginInflationError = { pluginId, error ->
			logger.error("Plugin layout inflation failed for {}", pluginId, error)
			handlePluginCrash(pluginId, error)
		}
	}

	private const val COLLATERAL_CRASH_WINDOW_MS = 3000L

	private fun writeException(throwable: Throwable?) =
		runCatching {
			// ignore errors
			File(FileUtil.getExternalStorageDir(), "idelog.txt")
				.writer()
				.buffered()
				.use { outputStream ->
					outputStream.write(ThrowableUtils.getFullStackTrace(throwable))
				}
		}

	private fun startLogcatReader() {
		if (ideLogcatReader != null) {
			// already started
			return
		}

		logger.info("Starting logcat reader...")
		ideLogcatReader = IDELogcatReader().also { it.start() }
	}

	private fun stopLogcatReader() {
		logger.info("Stopping logcat reader...")
		ideLogcatReader?.stop()
		ideLogcatReader = null
	}

	@Suppress("unused")
	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onPrefChanged(event: PreferenceChangeEvent) {
		val enabled = event.value as? Boolean?
		if (event.key == StatPreferences.STAT_OPT_IN) {
			if (enabled == true) {
				IDEApplication.instance.reportStatsIfNecessary()
			} else {
				IDEApplication.instance.cancelStatUploadWorker()
			}
		}
		if (event.key == DevOpsPreferences.KEY_DEVOPTS_DEBUGGING_DUMPLOGS) {
			if (enabled == true) {
				startLogcatReader()
			} else {
				stopLogcatReader()
			}
		} else if (event.key == GeneralPreferences.UI_MODE && GeneralPreferences.uiMode != AppCompatDelegate.getDefaultNightMode()) {
			AppCompatDelegate.setDefaultNightMode(GeneralPreferences.uiMode)
			EditorDecorationBridge.refresh()
		} else if (event.key == GeneralPreferences.SELECTED_LOCALE) {
			// Use empty locale list if the locale has been reset to 'System Default'
			val selectedLocale = GeneralPreferences.selectedLocale
			val localeListCompat =
				selectedLocale?.let {
					LocaleListCompat.create(LocaleProvider.getLocale(selectedLocale))
				} ?: LocaleListCompat.getEmptyLocaleList()

			AppCompatDelegate.setApplicationLocales(localeListCompat)
		}
	}
}
