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

package dev.mutwakil.androidide.activities.editor

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Process
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.annotation.GravityInt
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.collection.MutableIntIntMap
import androidx.core.graphics.Insets
import androidx.core.view.GravityCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.view.updatePaddingRelative
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.blankj.utilcode.constant.MemoryConstants
import com.blankj.utilcode.util.ConvertUtils.byte2MemorySize
import com.blankj.utilcode.util.FileUtils
import com.blankj.utilcode.util.ThreadUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetBehavior.BottomSheetCallback
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayout.Tab
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.R.string
import dev.mutwakil.androidide.actions.ActionItem.Location.EDITOR_FILE_TABS
import dev.mutwakil.androidide.activities.MainActivity
import dev.mutwakil.androidide.adapters.DiagnosticsAdapter
import dev.mutwakil.androidide.adapters.SearchListAdapter
import dev.mutwakil.androidide.api.BuildOutputProvider
import dev.mutwakil.androidide.api.LogsProvider
import dev.mutwakil.androidide.app.EdgeToEdgeIDEActivity
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.completion.kotlin.KotlinStubService
import dev.mutwakil.androidide.databinding.ActivityEditorBinding
import dev.mutwakil.androidide.databinding.ContentEditorBinding
import dev.mutwakil.androidide.databinding.LayoutDiagnosticInfoBinding
import dev.mutwakil.androidide.events.InstallationResultEvent
import dev.mutwakil.androidide.experimental.depsupdater.DependencyUpdaterDialog
import dev.mutwakil.androidide.floating.model.DockingManager
import dev.mutwakil.androidide.fragments.SearchResultFragment
import dev.mutwakil.androidide.fragments.sidebar.EditorSidebarFragment
import dev.mutwakil.androidide.fragments.sidebar.FileTreeFragment
import dev.mutwakil.androidide.handlers.EditorActivityLifecyclerObserver
import dev.mutwakil.androidide.handlers.LspHandler.registerLanguageServers
import dev.mutwakil.androidide.handlers.SnippetHandler.loadPluginSnippets
import dev.mutwakil.androidide.handlers.SnippetHandler.refreshPluginSnippets
import dev.mutwakil.androidide.indexing.service.IndexingState
import dev.mutwakil.androidide.interfaces.DiagnosticClickListener
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.lsp.models.DiagnosticItem
import dev.mutwakil.androidide.models.DiagnosticGroup
import dev.mutwakil.androidide.models.OpenedFile
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.models.SearchResult
import dev.mutwakil.androidide.preferences.internal.BuildPreferences
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.tasks.cancelIfActive
import dev.mutwakil.androidide.ui.CodeEditorView
import dev.mutwakil.androidide.ui.ContentTranslatingDrawerLayout
import dev.mutwakil.androidide.ui.MetricsCarouselController
import dev.mutwakil.androidide.ui.SwipeRevealLayout
import dev.mutwakil.androidide.uidesigner.UIDesignerActivity
import dev.mutwakil.androidide.utils.ActionMenuUtils.createMenu
import dev.mutwakil.androidide.utils.DialogUtils.newMaterialDialogBuilder
import dev.mutwakil.androidide.utils.FlashType
import dev.mutwakil.androidide.utils.InstallationOutcome
import dev.mutwakil.androidide.utils.InstallationResultHandler
import dev.mutwakil.androidide.utils.IntentUtils
import dev.mutwakil.androidide.utils.MemoryUsageWatcher
import dev.mutwakil.androidide.utils.MetricsAnnotationStore
import dev.mutwakil.androidide.utils.MetricsCsv
import dev.mutwakil.androidide.utils.MetricsCsvFile
import dev.mutwakil.androidide.utils.MetricsSnapshotAssembler
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashMessage
import dev.mutwakil.androidide.utils.getSidebarFragment
import dev.mutwakil.androidide.utils.resolveAttr
import dev.mutwakil.androidide.viewmodel.ApkInstallationViewModel
import dev.mutwakil.androidide.viewmodel.AppLogsCoordinator
import dev.mutwakil.androidide.viewmodel.AppLogsViewModel
import dev.mutwakil.androidide.viewmodel.BottomSheetViewModel
import dev.mutwakil.androidide.viewmodel.EditorViewModel
import dev.mutwakil.androidide.viewmodel.FileManagerViewModel
import dev.mutwakil.androidide.viewmodel.FileOpResult
import dev.mutwakil.androidide.viewmodel.IDELogsViewModel
import dev.mutwakil.androidide.viewmodel.IndexingStatusFormatter
import dev.mutwakil.androidide.viewmodel.MetricsViewModel
import dev.mutwakil.androidide.viewmodel.RecentProjectsViewModel
import dev.mutwakil.androidide.xml.resources.ResourceTableRegistry
import dev.mutwakil.androidide.xml.versions.ApiVersionsRegistry
import dev.mutwakil.androidide.xml.widgets.WidgetTableRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode.MAIN
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Base class for EditorActivity which handles most of the view related things.
 *
 * @author Akash Yadav
 */
@Suppress("MemberVisibilityCanBePrivate")
abstract class BaseEditorActivity :
	EdgeToEdgeIDEActivity(),
	TabLayout.OnTabSelectedListener,
	DiagnosticClickListener {
	protected val mLifecycleObserver = EditorActivityLifecyclerObserver()
	protected var diagnosticInfoBinding: LayoutDiagnosticInfoBinding? = null
	protected var filesTreeFragment: FileTreeFragment? = null
	protected var editorBottomSheet: BottomSheetBehavior<out View?>? = null
	private val metricsViewModel by viewModels<MetricsViewModel>()

	/**
	 * Sample history lives in [MetricsViewModel] so it survives configuration changes and activity
	 * recreation rather than depending on this activity's configChanges declaration (ADFA-5486).
	 */
	protected val memoryUsageWatcher get() = metricsViewModel.memoryUsageWatcher

	protected val networkUsageWatcher get() = metricsViewModel.networkUsageWatcher

	protected val powerUsageWatcher get() = metricsViewModel.powerUsageWatcher

	protected val metricsCarousel by lazy {
		MetricsCarouselController(
			memoryUsageWatcher = memoryUsageWatcher,
			networkUsageWatcher = networkUsageWatcher,
			powerUsageWatcher = powerUsageWatcher,
			lineColorFor = Companion::getMemUsageLineColorFor,
			annotations = metricsViewModel.annotations,
		)
	}

	/**
	 * The metrics file to attach to feedback, or `null` when there is nothing to say (ADFA-5534).
	 *
	 * A report of "it got slow" arrives with no way to correlate it against anything; the session's
	 * own samples turn that into something diagnosable.
	 *
	 * Assembled and written off the main thread: MetricsSnapshotAssembler is @AnyThread and takes
	 * each watcher's own history lock, and the file is up to a megabyte and gzipped on the way out.
	 * Returns null when nothing has been sampled, so feedback sent from a freshly started IDE
	 * carries no empty attachment -- the writer would happily produce a header-only file, and
	 * sending one is the caller's decision, not its.
	 */
	private suspend fun metricsAttachmentForFeedback(): File? {
		// Off the main thread. MetricsSnapshotAssembler is @AnyThread precisely because a crash
		// arrives on whatever thread threw -- every read inside takes the watcher's own history
		// lock. Forcing it onto the UI thread allocated eleven LongArray(3600) and copied 39,600
		// longs there, while contending for three locks the samplers hold.
		val snapshot =
			withContext(Dispatchers.IO) {
				MetricsSnapshotAssembler.assemble(
					context = this@BaseEditorActivity,
					memory = memoryUsageWatcher,
					network = networkUsageWatcher,
					power = powerUsageWatcher,
					annotations = metricsViewModel.annotations,
				)
			}
		if (!snapshot.hasRows) {
			return null
		}
		return withContext(Dispatchers.IO) {
			MetricsCsvFile.writeForReport(applicationContext, snapshot)
		}
	}

	/** Records a significant event for the charts to annotate (ADFA-5486). */
	fun recordMetricsAnnotation(label: String) {
		metricsViewModel.annotations.record(label)
	}

	/**
	 * Marks a build outcome on the charts (ADFA-5509).
	 *
	 * Separate from [recordMetricsAnnotation] so a build outcome cannot be recorded as an ordinary
	 * task marker, which the throttle is allowed to drop -- and so a task name cannot be recorded
	 * as an outcome, which would give it an unthrottled marker in the error colour.
	 */
	fun recordBuildAnnotation(kind: MetricsAnnotationStore.Kind) {
		metricsViewModel.annotations.recordBuild(kind)
	}

	private val fileManagerViewModel by viewModels<FileManagerViewModel>()

	var isDestroying = false
		protected set

	/**
	 * Whether the metrics samplers have been started this session. See
	 * [startMetricsSamplingIfNeeded]; nothing samples until the carousel is first shown.
	 */
	private var metricsSamplingStarted = false

	/**
	 * Editor activity's [CoroutineScope] for executing tasks in the background.
	 */
	protected val editorActivityScope = CoroutineScope(Dispatchers.Default)

	var uiDesignerResultLauncher: ActivityResultLauncher<Intent>? = null
	val editorViewModel by viewModels<EditorViewModel>()
	val recentProjectsViewModel by viewModels<RecentProjectsViewModel>()

	val appLogsViewModel by viewModels<AppLogsViewModel>()
	val bottomSheetViewModel by viewModels<BottomSheetViewModel>()
	val apkInstallationViewModel by viewModels<ApkInstallationViewModel>()

	/** Opens the panel at the bottom with [tab], over a drawer that is open. */
	fun showBottomPanel(
		@BottomSheetViewModel.TabDef tab: Int,
	) {
		_binding?.root?.closeDrawer(GravityCompat.START)
		bottomSheetViewModel.setSheetState(BottomSheetBehavior.STATE_EXPANDED, tab)
	}

	var appLogsCoordinator: AppLogsCoordinator? = null

	@Suppress("ktlint:standard:backing-property-naming")
	internal var _binding: ActivityEditorBinding? = null
	val binding: ActivityEditorBinding
		get() = checkNotNull(_binding) { "Activity has been destroyed" }
	val content: ContentEditorBinding
		get() = binding.content

	override val subscribeToEvents: Boolean
		get() = true

	private lateinit var dependencyUpdater: DependencyUpdaterDialog

	protected val contentOrNull: ContentEditorBinding?
		get() {
			if (_binding == null || isDestroyed || isDestroying) {
				return null
			}
			return _binding!!.content
		}

	private val onBackPressedCallback: OnBackPressedCallback =
		object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				if (binding.root.isDrawerOpen(GravityCompat.START)) {
					binding.root.closeDrawer(GravityCompat.START)
				} else if (provideCurrentEditor()?.editor?.dismissDocumentation() == true) {
					// The popup can show above a half expanded sheet.
					return
				} else if (bottomSheetViewModel.sheetState.value.sheetState != BottomSheetBehavior.STATE_COLLAPSED) {
					bottomSheetViewModel.setSheetState(BottomSheetBehavior.STATE_COLLAPSED)
				} else if (binding.swipeReveal.isOpen) {
					binding.swipeReveal.close()
				} else {
					doConfirmProjectClose()
				}
			}
		}

	private var isImeVisible = false
	private var contentCardRealHeight: Int? = null
	private val editorLayoutCorners by lazy {
		resources.getDimensionPixelSize(R.dimen.editor_container_corners).toFloat()
	}

	private var optionsMenuInvalidator: Runnable? = null

	companion object {
		/**
		 * The plot colour for a watched process.
		 *
		 * Lives on the companion, not on the activity: a bound reference to an activity method is
		 * handed to [MetricsCarouselController], which is in turn handed to the floating window and
		 * outlives an activity recreation. A pure function of the process name has no business
		 * pinning an activity in memory, and this one is exactly that.
		 *
		 * An unrecognised name falls back rather than throwing. This is reached from the
		 * once-a-second sample listener and from RecyclerView's bind pass, so a name nobody added a
		 * colour for would take the editor down from a timer callback or mid-layout -- a crash for
		 * the sake of a line colour. 5d00a796a and 4c65554e5 each established that; this branch
		 * removed it again, so it is written down here rather than rediscovered a fourth time.
		 */
		@JvmStatic
		fun getMemUsageLineColorFor(proc: MemoryUsageWatcher.ProcessMemoryInfo): Int =
			when (proc.pname) {
				PROC_IDE -> Color.BLUE
				PROC_GRADLE_TOOLING -> Color.RED
				PROC_GRADLE_DAEMON -> Color.GREEN
				else -> Color.GRAY
			}

		// Aliases, not copies. The names belong to the CSV, whose header is a published contract;
		// see MetricsCsv.PROC_IDE for why they live there. Kept as protected members because
		// subclasses use them.
		protected val PROC_IDE = MetricsCsv.PROC_IDE

		@JvmStatic
		protected val PROC_GRADLE_TOOLING = MetricsCsv.PROC_GRADLE_TOOLING

		@JvmStatic
		protected val PROC_GRADLE_DAEMON = MetricsCsv.PROC_GRADLE_DAEMON

		@JvmStatic
		protected val log: Logger = LoggerFactory.getLogger(BaseEditorActivity::class.java)

		private const val OPTIONS_MENU_INVALIDATION_DELAY = 150L

		const val EDITOR_CONTAINER_SCALE_FACTOR = 0.87f
		const val KEY_BOTTOM_SHEET_SHOWN = "editor_bottomSheetShown"
		const val KEY_PROJECT_PATH = "saved_projectPath"
	}

	protected abstract fun provideCurrentEditor(): CodeEditorView?

	protected abstract fun provideEditorAt(index: Int): CodeEditorView?

	private fun addPluginFileTabItems(
		menu: Menu,
		position: Int,
	) {
		if (position !in 0 until editorViewModel.getOpenedFileCount()) return
		val file = editorViewModel.getOpenedFile(position)
		IDEApplication
			.getPluginManager()
			?.getFileTabMenuItems(file)
			?.filter { it.isVisible }
			?.forEach { item ->
				FileTabMenu
					.add(menu, FileTabMenu.ORDER_PLUGIN, item.title) {
						runCatching { item.action() }.onFailure { log.error("Plugin file tab action failed", it) }
					}.isEnabled = item.isEnabled
			}
	}

	private fun addUndockItem(
		menu: Menu,
		position: Int,
	) {
		if (position !in 0 until editorViewModel.getOpenedFileCount()) return
		FileTabMenu.add(menu, FileTabMenu.ORDER_UNDOCK, getString(string.undock)) { undockFileTab(position) }
	}

	/** Moves the file tab at [fileIndex] into a floating window over other apps. */
	protected abstract fun undockFileTab(fileIndex: Int)

	protected open fun hasPluginTabs(): Boolean = false

	protected open fun isPluginTab(position: Int): Boolean = false

	protected open fun showPluginTabMenu(
		anchor: View,
		position: Int,
	) = Unit

	/** Shows the tabs while a file or a plugin tab is open, the empty screen otherwise. */
	internal fun updateEditorVisibility() {
		val empty = editorViewModel.getOpenedFileCount() == 0 && !hasPluginTabs()
		content.apply {
			tabs.visibility = if (empty) View.GONE else View.VISIBLE
			viewContainer.displayedChild = if (empty) 1 else 0
		}
		invalidateOptionsMenu()
	}

	abstract fun doOpenFile(
		file: File,
		selection: Range?,
	)

	protected abstract fun doDismissSearchProgress()

	protected abstract fun getOpenedFiles(): List<OpenedFile>

	internal abstract fun doConfirmProjectClose()

	// whatever a genuinely live sibling instance set up instead.
	private var didCompleteLiveOnCreate = false

	// Set once onCreate gets past its early return: a doomed instance must not detach a live one.
	private var attachedToPlugins = false

	val ideLogsViewModel by viewModels<IDELogsViewModel>()

	protected open fun preDestroy() {
		if (attachedToPlugins) {
			BuildOutputProvider.clearBottomSheet()
			// A rotation keeps both view models and re-attaches them in the new onCreate.
			if (!isChangingConfigurations) LogsProvider.detach(appLogsViewModel, ideLogsViewModel)
			IDEApplication.getPluginManager()?.setSnippetRefreshListener(null)
		}
		// Same reasoning as onPause: a floating carousel is bound to the window, not to these
		// views. On a real teardown the window goes with the editor, so releasing the controller
		// then is correct -- but the window has to be told, first. Closing the controller under a
		// window that is still on screen left frozen charts and dead camera and CSV buttons, with
		// nothing saying the data source had gone; the watchers stop with MetricsViewModel anyway,
		// so there is no version of this where the floating carousel outlives the editor usefully.
		if (isDestroying) {
			closeFloatingMetricsCarousel()
		}
		if (!isMetricsCarouselUndocked() || isDestroying) {
			metricsCarousel.unbind()
		}
		if (isDestroying) {
			metricsCarousel.close()
		}

		_binding = null

		optionsMenuInvalidator?.also {
			ThreadUtils.getMainHandler().removeCallbacks(it)
		}

		appLogsCoordinator?.also(lifecycle::removeObserver)
		appLogsCoordinator = null

		optionsMenuInvalidator = null

		apkInstallationViewModel.destroy(this)

		if (isDestroying) {
			// Sampling itself is stopped by MetricsViewModel.onCleared; the history has to outlive a
			// recreation, so it must not be torn down whenever this activity goes away.
			memoryUsageWatcher.listener = null
			// The third one too. It was missed when the power page was added, and only
			// metricsCarousel.unbind() a few lines above was releasing it -- under an identity
			// check, and skipped entirely for an undocked carousel. Asymmetry here is what hides
			// which watcher is holding a dead controller.
			powerUsageWatcher.listener = null
			editorActivityScope.cancelIfActive("Activity is being destroyed")
		}
	}

	protected open fun postDestroy() {
		if (didCompleteLiveOnCreate && isDestroying) {
			Lookup.getDefault().unregisterAll()
			ApiVersionsRegistry.getInstance().clear()
			ResourceTableRegistry.getInstance().clear()
			WidgetTableRegistry.getInstance().clear()
		}
	}

	override fun bindLayout(): View {
		this._binding = ActivityEditorBinding.inflate(layoutInflater)
		this.diagnosticInfoBinding = this.content.diagnosticInfo
		return this.binding.root
	}

	override fun onApplyWindowInsets(insets: WindowInsetsCompat) {
		super.onApplyWindowInsets(insets)
		val height = contentCardRealHeight ?: return
		val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())

		_binding?.content?.bottomSheet?.setImeVisible(imeInsets.bottom > 0)
		_binding?.contentCard?.updateLayoutParams<ViewGroup.LayoutParams> {
			this.height = height - imeInsets.bottom
		}

		val isImeVisible = imeInsets.bottom > 0
		if (this.isImeVisible != isImeVisible) {
			this.isImeVisible = isImeVisible
			onSoftInputChanged()
		}
	}

	override fun onApplySystemBarInsets(insets: Insets) {
		super.onApplySystemBarInsets(insets)
		this._binding?.apply {
			drawerSidebar
				.getFragment<EditorSidebarFragment>()
				.onApplyWindowInsets(insets)

			content.apply {
				editorAppBarLayout.updatePadding(
					top = insets.top,
				)
				editorToolbar.updatePaddingRelative(
					start = editorToolbar.paddingStart + insets.left,
					end = editorToolbar.paddingEnd + insets.right,
				)
			}
		}
	}

	@Subscribe(threadMode = MAIN)
	open fun onInstallationResult(event: InstallationResultEvent) {
		val intent = event.intent
		if (isDestroying) {
			return
		}

		when (val outcome = InstallationResultHandler.onResult(this, intent)) {
			is InstallationOutcome.Success -> doLaunchApp(outcome.packageName)
			is InstallationOutcome.Failure -> showInstallFailure(outcome)
			InstallationOutcome.NoAction -> Unit
		}
	}

	/** A conflict with a known app offers to uninstall it, since that is the only way forward. */
	private fun showInstallFailure(failure: InstallationOutcome.Failure) {
		val conflicting = (failure as? InstallationOutcome.Failure.Conflict)?.packageName
		if (conflicting == null) {
			flashError(failure.messageRes)
			return
		}
		newMaterialDialogBuilder(this)
			.setTitle(string.msg_install_conflict_title)
			.setMessage(getString(string.msg_install_conflict_message, conflicting))
			.setPositiveButton(string.uninstall_plugin) { _, _ ->
				startActivity(InstallationResultHandler.createUninstallIntent(conflicting))
			}.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun doLaunchApp(
		packageName: String,
		debug: Boolean = false,
	) {
		val context = this
		val performLaunch = {
			activityScope.launch {
				IntentUtils.launchApp(
					context = context,
					packageName = packageName,
					debug = debug,
				)
			}
		}

		if (BuildPreferences.launchAppAfterInstall) {
			performLaunch()
			return
		}

		Snackbar
			.make(
				content.realContainer,
				string.msg_action_open_application,
				Snackbar.LENGTH_LONG,
			).setAction(string.yes) { performLaunch() }
			.show()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		// The OS can recreate EditorActivity after process death without routing through
		// MainActivity, leaving the ProjectManagerImpl singleton's lateinit projectPath unset.
		// Restore it from the saved state, the launch intent, or the last opened project.
		val restoredProjectPath =
			savedInstanceState?.getString(KEY_PROJECT_PATH)?.takeIf { it.isNotBlank() }
				?: intent?.getStringExtra("PROJECT_PATH")?.takeIf { it.isNotBlank() }
				?: GeneralPreferences.lastOpenedProject
					.takeIf { it.isNotBlank() && it != GeneralPreferences.NO_OPENED_PROJECT }
		if (restoredProjectPath != null) {
			ProjectManagerImpl.getInstance().projectPath = restoredProjectPath
		}
		super.onCreate(savedInstanceState)

		// If we still have no project path after every fallback, we cannot safely build the
		// editor UI (setupToolbar -> getProjectName dereferences the project path). Route the
		// user back to MainActivity instead of crashing.
		if (ProjectManagerImpl.getInstance().projectDirPath.isBlank()) {
			log.warn("No project path available in EditorActivity.onCreate(); returning to MainActivity")
			startActivity(Intent(this, MainActivity::class.java))
			finish()
			return
		}

		appLogsCoordinator =
			AppLogsCoordinator(appLogsViewModel)
				.also(lifecycle::addObserver)

		this.optionsMenuInvalidator = Runnable { super.invalidateOptionsMenu() }

		registerLanguageServers()

		LogsProvider.attach(appLogsViewModel, ideLogsViewModel)
		loadPluginSnippets()
		IDEApplication.getPluginManager()?.setSnippetRefreshListener(::refreshPluginSnippets)
		attachedToPlugins = true

		onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
		lifecycle.addObserver(mLifecycleObserver)

		setSupportActionBar(content.editorToolbar)

		setupDrawers()
		content.tabs.addOnTabSelectedListener(this)

		setupStateObservers()
		setupViews()

		setupContainers()
		setupDiagnosticInfo()

		uiDesignerResultLauncher =
			registerForActivityResult(
				StartActivityForResult(),
				this::handleUiDesignerResult,
			)

		setupMetricsCarousel()
		watchMemory()
		observeFileOperations()

		didCompleteLiveOnCreate = true
	}

	private fun setupDependencyUpdater() {
		if (BuildPreferences.isDependenciesUpdaterEnabled) {
			val projectDir = File(ProjectManagerImpl.getInstance().projectDirPath)

			val buildFile = findModuleBuildFile(projectDir)
			val tomlFile = findLibsVersionsToml(projectDir)

			if (buildFile == null) {
				log.debug("No module-level build file found for dependency updater")
				return
			}

			log.debug("Setting up dependency updater with build file: ${buildFile.absolutePath}")

			dependencyUpdater =
				DependencyUpdaterDialog(
					context = this,
					lifecycleOwner = this,
					buildGradleFile = buildFile,
					libsVersionsTomlFile = tomlFile,
					onDependenciesUpdated = {
						val currentFile = provideCurrentEditor()?.file
						if (currentFile != null && currentFile.absolutePath == buildFile.absolutePath) {
							provideCurrentEditor()?.editor?.text?.let { text ->
								val updatedContent = buildFile.readText()
								text.delete(
									0,
									0,
									text.lineCount - 1,
									text.getColumnCount(text.lineCount - 1),
								)
								text.insert(0, 0, updatedContent)
							}
						}
					},
				)

			log.debug("Calling checkForUpdates()")
			dependencyUpdater.checkForUpdates()
		}
	}

	private fun findModuleBuildFile(projectDir: File): File? {
		val possibleNames = listOf("build.gradle.kts", "build.gradle")

		projectDir.listFiles()?.forEach { file ->
			if (file.isDirectory && !file.name.startsWith(".")) {
				for (name in possibleNames) {
					val buildFile = File(file, name)
					if (buildFile.exists() && buildFile.isFile) {
						try {
							val content = buildFile.readText()
							if (content.contains("android {") &&
								(content.contains("namespace") || content.contains("applicationId"))
							) {
								log.debug("Found module build file: ${buildFile.absolutePath}")
								return buildFile
							}
						} catch (e: Exception) {
							log.warn("Failed to read build file: ${buildFile.absolutePath}", e)
						}
					}
				}
			}
		}

		for (name in possibleNames) {
			val buildFile = File(projectDir, name)
			if (buildFile.exists() && buildFile.isFile) {
				log.debug("Found root build file: ${buildFile.absolutePath}")
				return buildFile
			}
		}

		log.warn("No module-level build file found in project directory")
		return null
	}

	private fun findLibsVersionsToml(projectDir: File): File? {
		val tomlFile = File(projectDir, "gradle/libs.versions.toml")
		if (tomlFile.exists() && tomlFile.isFile) {
			log.debug("Found toml file: ${tomlFile.absolutePath}")
			return tomlFile
		}
		log.debug("No libs.versions.toml file found")
		return null
	}

	protected fun onFileLoaded(
		editor: CodeEditorView,
		file: File,
	) {
		if (file.name == "build.gradle.kts" || file.name == "build.gradle") {
			log.debug("Build file detected: ${file.name}, setting up dependency updater")
			setupDependencyUpdater()
		}
	}

	/**
	 * Starts the three samplers, once per session, when the carousel is first shown.
	 *
	 * The strip lives behind [SwipeRevealLayout] and is closed on launch, so a user who never drags
	 * the app bar down never sees it -- and used to pay for it anyway: three loops reading /proc,
	 * TrafficStats and the battery every tick, three listener chains, and three renderers redrawing
	 * a chart underneath an opaque card. ADFA-5199 measured the single-chart version of this at
	 * ~19% of a core with the editor idle; there are three watchers now.
	 *
	 * Starting late rather than pausing and resuming, because a pause would leave a hole in the
	 * middle of the buffers and the renderer still positions samples by index rather than by their
	 * recorded time (ADFA-5660). A later start shortens the history without breaking that
	 * assumption, which is what `watchedSinceMillis` already exists to describe.
	 */
	private fun startMetricsSamplingIfNeeded() {
		metricsSamplingStarted = true
		if (!memoryUsageWatcher.isWatching) {
			memoryUsageWatcher.startWatching()
		}
		// isSupported too: where TrafficStats has no per-UID counters the loop clears `watching`
		// and breaks, so this gate alone relaunched a coroutine that sampled once, repainted a
		// permanently-zero chart and died -- on every single resume, for the life of the session.
		if (!networkUsageWatcher.isWatching && networkUsageWatcher.isSupported) {
			networkUsageWatcher.startWatching()
		}
		if (!powerUsageWatcher.isWatching) {
			powerUsageWatcher.startWatching()
		}
	}

	private fun onSwipeRevealDragProgress(progress: Float) {
		if (progress > 0f) {
			startMetricsSamplingIfNeeded()
		}
		_binding?.apply {
			contentCard.progress = progress
			val insetsTop = systemBarInsets?.top ?: 0
			content.editorAppBarLayout.updatePadding(
				top = (insetsTop * (1f - progress)).roundToInt(),
			)
			metricsCarousel.pager?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
				topMargin = (insetsTop * progress).roundToInt()
			}
		}
	}

	private fun setupMetricsCarousel() {
		binding.memUsageView.root.onTwoFingerTap = ::onMetricsCarouselUndockRequested
		binding.memUsageView.metricsUndockedMessage.setOnClickListener {
			onMetricsCarouselRedockRequested()
		}

		// Ask where the carousel is before binding one here. Only one can be live at a time, and
		// the floating one outlives this activity -- so an activity recreated while it is floating
		// (a night-mode or locale change, or leaving the editor and coming back) used to bind a
		// second carousel into the strip and leave the floating one attached to a destroyed
		// activity's views, frozen, with the strip showing no sign that it had gone anywhere.
		//
		// [setMetricsCarouselUndocked] is the same call the undock request makes, so the strip
		// shows the "tap to bring them back" message and tapping it re-docks onto *this*
		// activity's controller.
		setMetricsCarouselUndocked(isMetricsCarouselUndocked())
	}

	/**
	 * A two-finger tap on the carousel asks for it to be floated. Overridden where the floating
	 * window machinery lives; a no-op here.
	 */
	protected open fun onMetricsCarouselUndockRequested() = Unit

	/** Whether the carousel is currently floating rather than docked here. */
	protected open fun isMetricsCarouselUndocked(): Boolean = false

	/** Dismisses the floating carousel window, if one is up. Overridden where docking is wired. */
	protected open fun closeFloatingMetricsCarousel() = Unit

	/** A tap on the "tap to bring them back" message asks for the floating carousel to re-dock. */
	protected open fun onMetricsCarouselRedockRequested() = Unit

	/**
	 * Swaps the carousel for the message explaining where it has gone, or back again.
	 *
	 * Only one carousel can be live at a time, so undocking moves it out of the editor. Without the
	 * message the reveal would open on an empty strip, and a window dragged off screen would leave
	 * no way back.
	 */
	@UiThread
	protected fun setMetricsCarouselUndocked(undocked: Boolean) {
		val view = _binding?.memUsageView ?: return
		view.root.setUndocked(undocked)

		if (undocked) {
			metricsCarousel.unbind()
		} else {
			metricsCarousel.bind(view)
			metricsCarousel.refresh()
		}
	}

	private fun watchMemory() {
		memoryUsageWatcher.watchProcess(Process.myPid(), PROC_IDE)
		resetMemUsageChart()
	}

	/**
	 * Plots the Gradle daemon, reported by the tooling server once a build has spawned it.
	 *
	 * The daemon is the largest of the three watched processes -- larger than the IDE and the
	 * tooling server together on a Compose project -- and it is the likeliest reason a build is slow
	 * or is killed on a small device. Until ADFA-5514 it was the one process the chart did not show.
	 */
	fun watchGradleDaemon(pid: Int) {
		memoryUsageWatcher.watchProcess(pid, PROC_GRADLE_DAEMON)
		resetMemUsageChart()
	}

	/**
	 * Stops plotting the Gradle daemon [pid], which has exited.
	 *
	 * Not on build finish: a daemon outlives the build that spawned it and goes on holding its heap
	 * while idle, which is the number worth showing on a device that is short of memory.
	 *
	 * By pid rather than by name, so a late exit cannot take out its successor's line. Removing "the
	 * Gradle daemon" would: a daemon that dies as the next build starts one is two reports racing
	 * over one row, and [watchProcess]'s `unique` has already dropped the old pid by then, so this
	 * is a no-op in exactly the case where the name would have been wrong.
	 */
	fun unwatchGradleDaemon(pid: Int) {
		memoryUsageWatcher.unwatchProcess(pid)
		resetMemUsageChart()
	}

	/**
	 * Rebuilds the memory chart for the currently watched processes. Call after starting or stopping
	 * watching a process.
	 */
	protected fun resetMemUsageChart() {
		metricsCarousel.onWatchedProcessesChanged()
	}

	override fun onPause() {
		super.onPause()

		// Sampling continues while backgrounded so the history has no gaps; the x axis assumes
		// evenly spaced samples and would otherwise misreport their age (ADFA-5486). Only the
		// carousel goes, so nothing updates a chart nobody is looking at.
		// Not while it is floating: the controller is then bound to the window's own views, and
		// unbinding would clear the watcher listeners and detach the renderers -- leaving the
		// overlay showing a chart that never updates again, which is the one state undocking
		// exists for. onResume already guards its rebind the same way.
		if (!isMetricsCarouselUndocked()) {
			metricsCarousel.unbind()
		}

		this.isDestroying = isFinishing
	}

	override fun onResume() {
		super.onResume()
		invalidateOptionsMenu()

		if (!isMetricsCarouselUndocked()) {
			_binding?.let { metricsCarousel.bind(it.memUsageView) }
		}
		// Only what was already sampling, and the floating case, which shows the carousel without
		// the strip ever being dragged open. Everything else waits for the first reveal.
		if (metricsSamplingStarted || isMetricsCarouselUndocked()) {
			startMetricsSamplingIfNeeded()
		}

		if (!isMetricsCarouselUndocked()) {
			// Draw whatever was sampled while away, rather than waiting for the next tick.
			metricsCarousel.refresh()
		}

		apkInstallationViewModel.reloadStatus(this)

		try {
			getFileTreeFragment()?.listProjectFiles()
		} catch (th: Throwable) {
			log.error("Failed to update files list", th)
			flashError(string.msg_failed_list_files)
		}
	}

	override fun onStop() {
		super.onStop()
		checkIsDestroying()
	}

	override fun onDestroy() {
		checkIsDestroying()
		preDestroy()
		super.onDestroy()
		postDestroy()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(KEY_PROJECT_PATH, IProjectManager.getInstance().projectDirPath)
		super.onSaveInstanceState(outState)
	}

	override fun invalidateOptionsMenu() {
		val mainHandler = ThreadUtils.getMainHandler()
		optionsMenuInvalidator?.also {
			mainHandler.removeCallbacks(it)
			mainHandler.postDelayed(it, OPTIONS_MENU_INVALIDATION_DELAY)
		}
	}

	override fun onTabSelected(tab: Tab) {
		val position = tab.position
		editorViewModel.displayedFileIndex = position

		if (isPluginTab(position)) {
			// No editor is active while a plugin tab is shown.
			editorViewModel.setCurrentFile(-1, null)
			editorViewModel.displayedFileIndex = position
			invalidateOptionsMenu()
			return
		}

		// A tab being inserted can be selected before its editor is registered.
		val editorView = provideEditorAt(position) ?: return
		editorView.onEditorSelected()

		editorViewModel.setCurrentFile(position, editorView.file)
		refreshSymbolInput(editorView)
		invalidateOptionsMenu()
	}

	override fun onTabUnselected(tab: Tab) {}

	override fun onTabReselected(tab: Tab) {
		if (isPluginTab(tab.position)) {
			showPluginTabMenu(tab.view, tab.position)
			return
		}
		val popup = createMenu(this, tab.view, EDITOR_FILE_TABS, true)
		addUndockItem(popup.menu, tab.position)
		addPluginFileTabItems(popup.menu, tab.position)
		popup.show()
	}

	override fun onGroupClick(group: DiagnosticGroup?) {
		if (group?.file?.exists() == true && FileUtils.isUtf8(group.file)) {
			doOpenFile(group.file, null)
			hideBottomSheet()
		}
	}

	override fun onDiagnosticClick(
		file: File,
		diagnostic: DiagnosticItem,
	) {
		doOpenFile(file, diagnostic.range)
		hideBottomSheet()
	}

	@JvmOverloads
	open fun handleSearchResults(
		map: Map<File, List<SearchResult>>?,
		dismissProgress: Boolean = true,
	) {
		val results = map ?: emptyMap()
		editorViewModel.onSearchResultsReady(results)

		bottomSheetViewModel.setSheetState(
			sheetState = BottomSheetBehavior.STATE_HALF_EXPANDED,
			currentTab = BottomSheetViewModel.TAB_SEARCH_RESULT,
		)
		// A pending plugin-search fan-out keeps the progress indicator up until it resolves,
		// so a query the built-in text search misses does not flash a terminal empty state.
		if (dismissProgress) {
			doDismissSearchProgress()
		}
	}

	open fun setSearchResultAdapter(adapter: SearchListAdapter) {
		content.bottomSheet.setSearchResultAdapter(adapter)
	}

	open fun setDiagnosticsAdapter(adapter: DiagnosticsAdapter) {
		content.bottomSheet.setDiagnosticsAdapter(adapter)
	}

	open fun hideBottomSheet() {
		if (editorBottomSheet?.state != BottomSheetBehavior.STATE_COLLAPSED) {
			bottomSheetViewModel.setSheetState(sheetState = BottomSheetBehavior.STATE_COLLAPSED)
		}
	}

	open fun showSearchResults() {
		if (editorBottomSheet?.state != BottomSheetBehavior.STATE_EXPANDED) {
			editorBottomSheet?.state = BottomSheetBehavior.STATE_EXPANDED
		}

		val index =
			content.bottomSheet.pagerAdapter.findIndexOfFragmentByClass(
				SearchResultFragment::class.java,
			)

		if (index >= 0 && index < content.bottomSheet.binding.tabs.tabCount) {
			content.bottomSheet.binding.tabs
				.getTabAt(index)
				?.select()
		}
	}

	open fun handleDiagnosticsResultVisibility(errorVisible: Boolean) {
		content.bottomSheet.handleDiagnosticsResultVisibility(errorVisible)
	}

	open fun handleSearchResultVisibility(errorVisible: Boolean) {
		content.bottomSheet.handleSearchResultVisibility(errorVisible)
	}

	open fun showFirstBuildNotice() {
		newMaterialDialogBuilder(this)
			.setPositiveButton(android.R.string.ok, null)
			.setTitle(string.title_first_build)
			.setMessage(string.msg_first_build)
			.setCancelable(false)
			.create()
			.show()
	}

	open fun getFileTreeFragment(): FileTreeFragment? {
		if (filesTreeFragment == null) {
			val editorSidebarFragment =
				supportFragmentManager.findFragmentByTag(
					EditorSidebarFragment.TAG,
				) as EditorSidebarFragment?
			filesTreeFragment =
				editorSidebarFragment?.getBinding()?.getSidebarFragment<FileTreeFragment>()
		}
		return filesTreeFragment
	}

	fun doSetStatus(
		text: CharSequence,
		@GravityInt gravity: Int,
	) {
		editorViewModel.statusText = text
		editorViewModel.statusGravity = gravity
	}

	fun refreshSymbolInput() {
		provideCurrentEditor()?.also { refreshSymbolInput(it) }
	}

	fun refreshSymbolInput(editor: CodeEditorView) {
		content.bottomSheet.refreshSymbolInput(editor)
	}

	private fun checkIsDestroying() {
		if (!isDestroying && isFinishing) {
			isDestroying = true
		}
	}

	private fun handleUiDesignerResult(result: ActivityResult) {
		if (result.resultCode != RESULT_OK || result.data == null) {
			log.warn(
				"UI Designer returned invalid result: resultCode={}, data={}",
				result.resultCode,
				result.data,
			)
			return
		}
		val generated = result.data!!.getStringExtra(UIDesignerActivity.RESULT_GENERATED_XML)
		if (TextUtils.isEmpty(generated)) {
			log.warn("UI Designer returned blank generated XML code")
			return
		}
		val view = provideCurrentEditor()
		val text =
			view?.editor?.text ?: run {
				log.warn("No file opened to append UI designer result")
				return
			}
		val endLine = text.lineCount - 1
		text.replace(0, 0, endLine, text.getColumnCount(endLine), generated)
	}

	private fun setupDrawers() {
		val toggle =
			ActionBarDrawerToggle(
				this,
				binding.editorDrawerLayout,
				content.editorToolbar,
				string.app_name,
				string.app_name,
			)

		binding.editorDrawerLayout.addDrawerListener(toggle)
		toggle.syncState()
		binding.apply {
			editorDrawerLayout.apply {
				childId = contentCard.id
				translationBehaviorStart = ContentTranslatingDrawerLayout.TranslationBehavior.FULL
				translationBehaviorEnd = ContentTranslatingDrawerLayout.TranslationBehavior.FULL
				setScrimColor(Color.TRANSPARENT)
			}
		}
	}

	private fun onUpdateProgressBarVisibility() {
		log.debug(
			"onBuildStatusChanged: isInitializing: ${editorViewModel.isInitializing}, isBuildInProgress: ${editorViewModel.isBuildInProgress}, isIndexing: ${editorViewModel.isIndexing}, isGeneratingStubs: ${editorViewModel.stubProgress.isActive}",
		)
		val visible = isStatusOwnedElsewhere || editorViewModel.isBackgroundWorkActive
		content.progressIndicator.visibility = if (visible) View.VISIBLE else View.GONE
		invalidateOptionsMenu()
	}

	/*
	 * Whether a build, project initialization or debugger start owns the progress bar and status slot.
	 * An internal build owns the same Gradle slot as a user build, but it does NOT relabel the Run
	 * button: the cancel affordance stays keyed off isBuildInProgress.
	 */
	private val isStatusOwnedElsewhere: Boolean
		get() = editorViewModel.isBuildInProgress || editorViewModel.isInitializing

	/** Runs [record], which stores a background progress in the view model, and shows the result. */
	private fun onBackgroundProgress(record: EditorViewModel.() -> Unit) {
		val wasActive = editorViewModel.isBackgroundWorkActive
		editorViewModel.record()
		if (editorViewModel.isBackgroundWorkActive != wasActive) {
			onUpdateProgressBarVisibility()
		}
		onUpdateBackgroundStatus()
	}

	private fun onUpdateBackgroundStatus() {
		editorViewModel.updateBackgroundStatus(isStatusOwnedElsewhere, backgroundStatus())
	}

	/** Indexing comes first: stub generation waits for it, also when a build starts it again half way. */
	private fun backgroundStatus(): CharSequence? {
		val indexing = editorViewModel.indexingState
		val stubs = editorViewModel.stubProgress
		return when {
			indexing is IndexingState.Indexing -> indexingStatus(indexing)
			stubs.isActive -> getString(string.status_generating_kotlin_stubs, stubs.completed, stubs.total)
			else -> null
		}
	}

	private fun indexingStatus(state: IndexingState.Indexing): CharSequence =
		IndexingStatusFormatter.format(
			state,
			jarCounts = { done, total -> getString(string.status_indexing_classes, done, total) },
			percent = { percent -> getString(string.status_indexing_percent, percent) },
			percentWithEta = { percent, left -> getString(string.status_indexing_percent_eta, percent, left) },
			lessThanMinute = { getString(string.status_indexing_less_than_minute) },
			minutesLeft = { minutes -> resources.getQuantityString(R.plurals.status_indexing_minutes_left, minutes, minutes) },
		)

	/*
	 * Deferred to the next main-loop message: the callbacks that clear a slot-owning flag often
	 * write their final status (e.g. "Build was cancelled") after clearing it, and the background
	 * text must replace that write rather than be overwritten by it.
	 */
	private fun postBackgroundStatusUpdate() {
		lifecycleScope.launch(Dispatchers.Main) { onUpdateBackgroundStatus() }
	}

	private fun setupStateObservers() {
		editorViewModel._isBuildInProgress.observe(this) {
			onUpdateProgressBarVisibility()
			postBackgroundStatusUpdate()
		}
		editorViewModel._isInitializing.observe(this) {
			onUpdateProgressBarVisibility()
			postBackgroundStatusUpdate()
		}
		editorViewModel._statusText.observe(this) {
			content.bottomSheet.setStatus(
				it.first,
				it.second,
			)
		}

		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				launch {
					bottomSheetViewModel.sheetState.collectLatest { state ->
						updateBottomSheetState(state = state)
					}
				}
				launch {
					ProjectManagerImpl
						.getInstance()
						.indexingServiceManager.state
						.collect { state -> onBackgroundProgress { onIndexingStateChanged(state) } }
				}
				launch {
					KotlinStubService.progress.collect { progress -> onBackgroundProgress { onStubProgressChanged(progress) } }
				}
			}
		}

		editorViewModel.observeFiles(this) { updateEditorVisibility() }

		if (!app.prefManager.getBoolean(
				KEY_BOTTOM_SHEET_SHOWN,
			) && editorBottomSheet?.state != BottomSheetBehavior.STATE_EXPANDED
		) {
			editorBottomSheet?.state = BottomSheetBehavior.STATE_EXPANDED
			ThreadUtils.runOnUiThreadDelayed({
				editorBottomSheet?.state = BottomSheetBehavior.STATE_COLLAPSED
				app.prefManager.putBoolean(KEY_BOTTOM_SHEET_SHOWN, true)
			}, 1500)
		}

		binding.contentCard.progress = 0f
		binding.swipeReveal.dragListener =
			object : SwipeRevealLayout.OnDragListener {
				override fun onDragStateChanged(
					swipeRevealLayout: SwipeRevealLayout,
					state: Int,
				) {}

				override fun onDragProgress(
					swipeRevealLayout: SwipeRevealLayout,
					progress: Float,
				) {
					onSwipeRevealDragProgress(progress)
				}
			}
	}

	fun updateBottomSheetState(state: BottomSheetViewModel.SheetState = BottomSheetViewModel.SheetState.EMPTY) {
		when (state.sheetState) {
			BottomSheetBehavior.STATE_DRAGGING, BottomSheetBehavior.STATE_SETTLING -> return
		}
		log.debug("updateSheetState: {}", state)
		content.bottomSheet.setCurrentTab(state.currentTab)
		if (editorBottomSheet?.state != state.sheetState) {
			editorBottomSheet?.state = state.sheetState
		}
	}

	private fun setupViews() {
		setupNoEditorView()
		setupBottomSheet()
	}

	private fun setupNoEditorView() {
		content.noEditorSummary.movementMethod = LinkMovementMethod()
		val filesSpan: ClickableSpan =
			object : ClickableSpan() {
				override fun onClick(widget: View) {
					binding.root.openDrawer(GravityCompat.START)
				}
			}
		val bottomSheetSpan: ClickableSpan =
			object : ClickableSpan() {
				override fun onClick(widget: View) {
					editorBottomSheet?.state = BottomSheetBehavior.STATE_EXPANDED
				}
			}
		val sb = SpannableStringBuilder()
		appendClickableSpan(sb, string.msg_drawer_for_files, filesSpan)
		appendClickableSpan(sb, string.msg_swipe_for_output, bottomSheetSpan)
		content.noEditorSummary.text = sb
	}

	private fun appendClickableSpan(
		sb: SpannableStringBuilder,
		@StringRes textRes: Int,
		span: ClickableSpan,
	) {
		val str = getString(textRes)
		val split = str.split("@@", limit = 3)
		if (split.size != 3) {
			// Not a valid format
			sb.append(str)
			sb.append('\n')
			return
		}
		sb.append(split[0])
		sb.append(split[1], span, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		sb.append(split[2])
		sb.append('\n')
	}

	private fun setupBottomSheet() {
		editorBottomSheet = BottomSheetBehavior.from<View>(content.bottomSheet)
		BuildOutputProvider.setBottomSheet(content.bottomSheet)
		editorBottomSheet?.addBottomSheetCallback(
			object : BottomSheetCallback() {
				override fun onStateChanged(
					bottomSheet: View,
					newState: Int,
				) {
					bottomSheetViewModel.setSheetState(sheetState = newState)
					if (newState == BottomSheetBehavior.STATE_EXPANDED) {
						val editor = provideCurrentEditor()
						editor?.editor?.ensureWindowsDismissed()
					}
				}

				override fun onSlide(
					bottomSheet: View,
					slideOffset: Float,
				) {
					content.apply {
						val editorScale = 1 - slideOffset * (1 - EDITOR_CONTAINER_SCALE_FACTOR)
						this.bottomSheet.onSlide()
						this.viewContainer.scaleX = editorScale
						this.viewContainer.scaleY = editorScale
					}
				}
			},
		)

		val observer: OnGlobalLayoutListener =
			object : OnGlobalLayoutListener {
				override fun onGlobalLayout() {
					contentCardRealHeight = binding.contentCard.height
					content.also {
						it.realContainer.pivotX = it.realContainer.width.toFloat() / 2f
						it.realContainer.pivotY =
							(it.realContainer.height.toFloat() / 2f) + (
								systemBarInsets?.run { bottom - top }
									?: 0
							)
						it.viewContainer.viewTreeObserver.removeOnGlobalLayoutListener(this)
					}
				}
			}

		content.apply {
			viewContainer.viewTreeObserver.addOnGlobalLayoutListener(observer)
			bottomSheet.setOffsetAnchors(editorToolbar, progressIndicator)
		}
	}

	private fun setupDiagnosticInfo() {
		val gd = GradientDrawable()
		gd.shape = GradientDrawable.RECTANGLE
		gd.setColor(-0xdededf)
		gd.setStroke(1, -0x1)
		gd.cornerRadius = 8f
		diagnosticInfoBinding?.root?.background = gd
		diagnosticInfoBinding?.root?.visibility = View.GONE
	}

	private fun setupContainers() {
		handleDiagnosticsResultVisibility(true)
		handleSearchResultVisibility(true)
	}

	private fun onSoftInputChanged() {
		if (!isDestroying) {
			invalidateOptionsMenu()
			content.bottomSheet.onSoftInputChanged()
		}
	}

	fun setEditorSearchModeActive(isActive: Boolean) {
		contentOrNull?.bottomSheet?.setSearchModeActive(isActive)
	}

	private fun showNeedHelpDialog() {
		val builder = newMaterialDialogBuilder(this)
		builder.setTitle(string.need_help)
		builder.setMessage(string.msg_need_help)
		builder.setPositiveButton(android.R.string.ok, null)
		builder.create().show()
	}

	private fun observeFileOperations() {
		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				fileManagerViewModel.operationResult.collect { result ->
					when (result) {
						is FileOpResult.Success -> {
							flashMessage(
								result.messageRes,
								FlashType.SUCCESS,
							)
						}

						is FileOpResult.Error -> {
							flashMessage(result.messageRes, FlashType.ERROR)
						}
					}
				}
			}
		}
	}
}
