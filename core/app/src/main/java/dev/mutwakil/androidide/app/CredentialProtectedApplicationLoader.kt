package dev.mutwakil.androidide.app

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.blankj.utilcode.util.ThrowableUtils
import com.google.android.material.color.DynamicColors
import dev.mutwakil.androidide.activities.CrashHandlerActivity
import dev.mutwakil.androidide.activities.editor.IDELogcatReader
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.eventbus.events.preferences.PreferenceChangeEvent
import dev.mutwakil.androidide.managers.ToolsManager
import dev.mutwakil.androidide.preferences.internal.DevOpsPreferences
import dev.mutwakil.androidide.preferences.internal.StatPreferences
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import dev.mutwakil.androidide.resources.localization.LocaleProvider
import dev.mutwakil.androidide.ui.themes.IDETheme
import dev.mutwakil.androidide.ui.themes.IThemeManager
import dev.mutwakil.androidide.utils.FileUtil
import dev.mutwakil.androidide.utils.VMUtils
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess
import dev.mutwakil.androidide.utils.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.UserManager
import androidx.work.WorkManager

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

		if (DevOpsPreferences.dumpLogs) {
			startLogcatReader()
		}
		withContext(Dispatchers.Main) {
			AppCompatDelegate.setDefaultNightMode(GeneralPreferences.uiMode)

		AppCompatDelegate.setDefaultNightMode(GeneralPreferences.uiMode)

		if (IThemeManager.getInstance().getCurrentTheme() == IDETheme.MATERIAL_YOU) {
			DynamicColors.applyToActivitiesIfAvailable(app)
		}
		}

		app.coroutineScope.launch(Dispatchers.IO) {
			// color schemes are stored in files
			// initialize scheme provider on the IO dispatcher
			IDEColorSchemeProvider.init()
		}

		if (!VMUtils.isJvm || VMUtils.isInstrumentedTest) {
			ToolsManager.init(app, null)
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
		exception: Throwable
	) {
		writeException(exception)

		// schedule crash handler activity to be shown
		runCatching {
			val intent = Intent()
			intent.action = CrashHandlerActivity.REPORT_ACTION
			intent.putExtra(
				CrashHandlerActivity.TRACE_KEY,
				ThrowableUtils.getFullStackTrace(exception)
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

	private fun writeException(throwable: Throwable?) = runCatching { // ignore errors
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