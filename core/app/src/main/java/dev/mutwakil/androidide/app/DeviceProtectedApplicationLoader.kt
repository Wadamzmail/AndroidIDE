package dev.mutwakil.androidide.app

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.mutwakil.androidide.BuildConfig
import dev.mutwakil.androidide.di.coreModule
import dev.mutwakil.androidide.events.AppEventsIndex
import dev.mutwakil.androidide.events.EditorEventsIndex
import dev.mutwakil.androidide.events.LspApiEventsIndex
import dev.mutwakil.androidide.events.LspJavaEventsIndex
import dev.mutwakil.androidide.events.ProjectsApiEventsIndex
import dev.mutwakil.androidide.handlers.CrashEventSubscriber
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import com.termux.shared.reflection.ReflectionUtils
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.greenrobot.eventbus.EventBus
import org.koin.android.ext.koin.androidContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.context.startKoin
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess
import dev.mutwakil.androidide.utils.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.mutwakil.androidide.ui.themes.IThemeManager
import dev.mutwakil.androidide.app.strictmode.StrictModeConfig
import dev.mutwakil.androidide.app.strictmode.StrictModeManager

/**
 * @author Akash Yadav
 */
internal object DeviceProtectedApplicationLoader : ApplicationLoader, DefaultLifecycleObserver,
	KoinComponent {

	private val logger = LoggerFactory.getLogger(DeviceProtectedApplicationLoader::class.java)

	private val crashEventSubscriber = CrashEventSubscriber()

	override suspend fun load(app: IDEApplication) {
		logger.info("Loading device protected storage context components...")
		
		runCatching {
			Environment.init(app)
			
	    // Enable StrictMode for debug builds
		StrictModeManager.install(
			StrictModeConfig(
				enabled = BuildConfig.DEBUG,
				isReprieveEnabled = true,
			),
		)
		
		}

		EventBus
			.builder()
			.addIndex(AppEventsIndex())
			.addIndex(EditorEventsIndex())
			.addIndex(ProjectsApiEventsIndex())
			.addIndex(LspApiEventsIndex())
			.addIndex(LspJavaEventsIndex())
			.installDefaultEventBus(true)

		EventBus.getDefault().register(crashEventSubscriber)

		EditorColorScheme.setDefault(SchemeAndroidIDE.newInstance(null))

		ReflectionUtils.bypassHiddenAPIReflectionRestrictions()
		
		app.coroutineScope.launch(Dispatchers.IO) {
			// early-init theme manager since it may need to perform disk reads
			IThemeManager.getInstance()
		}
	}

	fun handleUncaughtException(
		thread: Thread,
		exception: Throwable
	) {
		// we can't write logs to files, nor we can show the crash handler
		// activity to the user. Just report to Sentry and exit.
		
		IDEApplication.instance.uncaughtExceptionHandler?.uncaughtException(thread, exception)
		exitProcess(EXIT_CODE_CRASH)
	}

	override fun onStart(owner: LifecycleOwner) {
		super.onStart(owner)
	}

	override fun onStop(owner: LifecycleOwner) {
		super.onStop(owner)
	}
}