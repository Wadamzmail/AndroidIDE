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

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.EditText
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.graphics.drawable.DrawableWrapperCompat
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.drawerlayout.widget.DrawerLayout
import androidx.collection.MutableIntObjectMap
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.GravityCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.blankj.utilcode.util.ImageUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.R.string
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem.Location.EDITOR_TOOLBAR
import dev.mutwakil.androidide.actions.ActionsRegistry.Companion.getInstance
import dev.mutwakil.androidide.actions.FillMenuParams
import dev.mutwakil.androidide.activities.PluginManagerActivity
import dev.mutwakil.androidide.api.ActionContextProvider
import dev.mutwakil.androidide.app.EditorEvents
import dev.mutwakil.androidide.app.EditorProviderImpl
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.commands.CommandContext
import dev.mutwakil.androidide.commands.Dismissible
import dev.mutwakil.androidide.commands.EditorDismissOrder
import dev.mutwakil.androidide.commands.EditorFileOpener
import dev.mutwakil.androidide.commands.FileSearchController
import dev.mutwakil.androidide.commands.FileTreeSearchDismissible
import dev.mutwakil.androidide.commands.SidebarNavigator
import dev.mutwakil.androidide.completion.kotlin.KotlinStubService
import dev.mutwakil.androidide.di.APPLICATION_SCOPE
import dev.mutwakil.androidide.editor.floating.MetricsCarouselDockableContent
import dev.mutwakil.androidide.editor.language.treesitter.JavaLanguage
import dev.mutwakil.androidide.editor.language.treesitter.JsonLanguage
import dev.mutwakil.androidide.editor.language.treesitter.KotlinLanguage
import dev.mutwakil.androidide.editor.language.treesitter.LogLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TSLanguageRegistry
import dev.mutwakil.androidide.editor.language.treesitter.XMLLanguage
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.editor.ui.IDEEditor
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import dev.mutwakil.androidide.eventbus.events.plugin.PluginCrashedEvent
import dev.mutwakil.androidide.eventbus.events.preferences.PreferenceChangeEvent
import dev.mutwakil.androidide.events.PluginLanguagesChangedEvent
import dev.mutwakil.androidide.floating.model.DockingManager
import dev.mutwakil.androidide.floating.window.OverlayDialogs
import dev.mutwakil.androidide.filetree.FileIcons
import dev.mutwakil.androidide.fragments.sidebar.EditorSidebarFragment
import dev.mutwakil.androidide.interfaces.IEditorHandler
import dev.mutwakil.androidide.lsp.PluginLanguageSupport
import dev.mutwakil.androidide.models.OpenedFile
import dev.mutwakil.androidide.models.OpenedFilesCache
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.models.SaveResult
import dev.mutwakil.androidide.plugins.manager.build.PluginBuildActionManager
import dev.mutwakil.androidide.plugins.manager.fragment.PluginFragmentFactory
import dev.mutwakil.androidide.plugins.manager.ui.PluginEditorTabManager
import dev.mutwakil.androidide.plugins.manager.ui.PluginToolbarHost
import dev.mutwakil.androidide.plugins.manager.ui.PluginUiActionManager
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.projects.builder.BuildResult
import dev.mutwakil.androidide.shortcuts.KeyDispatchRequest
import dev.mutwakil.androidide.shortcuts.KeymapStore
import dev.mutwakil.androidide.shortcuts.ShortcutContext
import dev.mutwakil.androidide.shortcuts.keyShortcutDispatcherFor
import dev.mutwakil.androidide.shortcuts.reloadKeymap
import dev.mutwakil.androidide.shortcuts.typesText
import dev.mutwakil.androidide.tasks.executeAsync
import dev.mutwakil.androidide.ui.ARCHIVE_EXTENSIONS
import dev.mutwakil.androidide.ui.CodeEditorView
import dev.mutwakil.androidide.utils.DialogUtils.newMaterialDialogBuilder
import dev.mutwakil.androidide.utils.DialogUtils.newYesNoDialog
import dev.mutwakil.androidide.utils.EditorActivityActions
import dev.mutwakil.androidide.utils.EditorSidebarActions
import dev.mutwakil.androidide.utils.IntentUtils.openImage
import dev.mutwakil.androidide.utils.UniqueNameBuilder
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.utils.hasVisibleDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.koin.android.ext.android.inject
import org.koin.core.qualifier.named
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import kotlin.collections.set

/**
 * Base class for EditorActivity. Handles logic for working with file editors.
 *
 * @author Akash Yadav
 */
open class EditorHandlerActivity :
	ProjectHandlerActivity(),
	IEditorHandler,
	PluginToolbarHost {
	private val singleBuildListeners = CopyOnWriteArrayList<Consumer<BuildResult>>()

	protected val isOpenedFilesSaved = AtomicBoolean(false)

	private val fileTimestamps = ConcurrentHashMap<String, Long>()

	private val keymapStore: KeymapStore by inject()
	private val keyShortcutDispatcher by lazy { keyShortcutDispatcherFor(keymapStore) }

	private val appScope: CoroutineScope by inject(named(APPLICATION_SCOPE))

	// True once onCreate() has completed past its isFinishing check -- see there and preDestroy()
	// for why a doomed, finishing-from-birth instance must not run teardown meant only for an
	// instance that actually became the live one.
	private var didCompleteLiveOnCreate = false

	override fun dispatchKeyEvent(event: KeyEvent): Boolean =
		keyShortcutDispatcher.dispatch(
			event,
			KeyDispatchRequest(
				screen = ShortcutContext.EDITOR,
				hasModal = supportFragmentManager.hasVisibleDialog(),
				focusIsTextInput = currentFocus is EditText || (currentFocus is IDEEditor && event.typesText()),
			),
		) { CommandContext(createToolbarActionData(), commandCapabilities()) } || super.dispatchKeyEvent(event)

	private fun commandCapabilities(): List<Any> {
		val sidebar = EditorSidebarNavigator(editorViewModel, ::isStartDrawerOpen)
		val fileSearch = EditorFileSearchController(editorViewModel, ::getFileTreeFragment, ::focusStartDrawer)
		return listOf(
			sidebar,
			EditorBottomPanelController(bottomSheetViewModel),
			fileSearch,
			// The file is created off the main thread, and this screen can be gone by the time it is there.
			EditorFileOpener { file -> if (!isFinishing && !isDestroyed) openFileAndSelect(file, null) },
		) + editorDismissibles(sidebar, fileSearch)
	}

	private fun isStartDrawerOpen(): Boolean = _binding?.editorDrawerLayout?.isDrawerOpen(GravityCompat.START) == true

	private fun editorDismissibles(
		sidebar: SidebarNavigator,
		fileSearch: FileSearchController,
	): List<Dismissible> {
		val order =
			EditorDismissOrder(
				editorEntries =
					listOf(
						dismissible({ currentIdeEditor()?.isShowingPopupWindow == true }) {
							currentIdeEditor()?.ensureWindowsDismissed()
						},
						dismissible({ getCurrentEditor()?.isSearchOptionsShowing == true }) {
							getCurrentEditor()?.dismissSearchOptions()
						},
						dismissible({ getCurrentEditor()?.isSearchActive == true }, ::closeFindInFile),
					),
				drawerEntries =
					listOf(
						FileTreeSearchDismissible(sidebar, fileSearch),
						dismissible(::isStartDrawerOpen, ::closeStartDrawer),
					),
				screenEntries =
					listOf(
						dismissible(::isBottomPanelExpanded) {
							bottomSheetViewModel.setSheetState(sheetState = BottomSheetBehavior.STATE_COLLAPSED)
						},
					),
			)
		return if (isStartDrawerOpen()) order.whileDrawerOpen() else order.whileDrawerClosed()
	}

	private fun currentIdeEditor(): IDEEditor? = getCurrentEditor()?.editor

	private fun closeFindInFile() {
		getCurrentEditor()?.endSearch()
		currentIdeEditor()?.requestFocus()
	}

	private fun focusStartDrawer() {
		_binding?.startNav?.requestFocus()
	}

	private fun closeStartDrawer() {
		// A hidden drawer drops its focus to wherever Android picks; focus held elsewhere is left alone.
		val focusWasInDrawer = isFocusInStartDrawer()
		editorViewModel.startDrawerOpened = false
		if (focusWasInDrawer) {
			currentIdeEditor()?.requestFocus()
		}
	}

	private fun isFocusInStartDrawer(): Boolean {
		val drawer = _binding?.startNav ?: return false
		return generateSequence(currentFocus) { it.parent as? View }.any { it === drawer }
	}

	private fun isBottomPanelExpanded(): Boolean =
		when (bottomSheetViewModel.sheetBehaviorState) {
			BottomSheetBehavior.STATE_EXPANDED, BottomSheetBehavior.STATE_HALF_EXPANDED -> true
			else -> false
		}

	override fun doOpenFile(
		file: File,
		selection: Range?,
	) {
		openFileAndSelect(file, selection)
	}

	override fun doCloseAll() {
		closeAll({ })
	}

	override fun provideCurrentEditor(): CodeEditorView? = getCurrentEditor()

	override fun provideEditorAt(index: Int): CodeEditorView? = getEditorAtIndex(index)

	private val pluginTabs by lazy { PluginEditorTabs(this) }
	private val pluginTextScaler by lazy { PluginTextScaler(EditorPreferences.editorFontScale) }

	private val pluginTextScalerCallbacks =
		object : FragmentManager.FragmentLifecycleCallbacks() {
			override fun onFragmentViewCreated(
				manager: FragmentManager,
				fragment: Fragment,
				view: View,
				savedInstanceState: Bundle?,
			) {
				// Only a plugin's fragment comes from another class loader.
				if (fragment.javaClass.classLoader !== javaClass.classLoader) pluginTextScaler.track(view)
			}
		}
	private var pluginEditorProvider: EditorProviderImpl? = null

	override fun hasPluginTabs(): Boolean = !pluginTabs.isEmpty

	override fun isPluginTab(position: Int): Boolean = pluginTabs.idAt(position) != null

	/** Also called reflectively by the plugin manager's editor tab service. */
	fun selectPluginTabById(tabId: String): Boolean = pluginTabs.select(tabId)

	internal fun onPluginTabSelected(position: Int) {
		editorViewModel.setCurrentFile(-1, null)
		editorViewModel.displayedFileIndex = position
		invalidateOptionsMenu()
	}

	override fun showPluginTabMenu(
		anchor: View,
		position: Int,
	) {
		val tabId = pluginTabs.idAt(position) ?: return
		val title =
			content.tabs
				.getTabAt(position)
				?.text
				?.toString()
				.orEmpty()
		PopupMenu(this, anchor).apply {
			if (PluginEditorTabManager.getInstance().canCloseTab(tabId)) {
				menu.add(0, MENU_CLOSE_PLUGIN_TAB, 0, string.action_closeThis)
			}
			menu.add(0, MENU_UNDOCK_PLUGIN_TAB, 1, string.undock)
			setOnMenuItemClickListener { item ->
				// The position is looked up again: tabs may have changed while the menu was open.
				val current = pluginTabs.positionOf(tabId)
				when (item.itemId) {
					MENU_CLOSE_PLUGIN_TAB -> pluginTabs.close(current)
					MENU_UNDOCK_PLUGIN_TAB -> floatingTabController.floatPluginTab(tabId, title) { pluginTabs.close(current) }
				}
				true
			}
			show()
		}
	}

	override fun refreshPluginToolbarActions() {
		runOnUiThread { invalidateOptionsMenu() }
	}

	private fun closeAllPluginTabs() {
		pluginTabs.releaseAll()
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onPluginLanguagesChanged(
		@Suppress("UNUSED_PARAMETER") event: PluginLanguagesChangedEvent,
	) {
		reloadChangedPluginLanguages()
	}

	private fun reloadChangedPluginLanguages() {
		val fileTypes = PluginLanguageSupport.takeChangedFileTypes()
		if (fileTypes.isEmpty()) return
		val editors =
			editorViewModel
				.getOpenedFiles()
				.filter { it.extension.lowercase() in fileTypes }
				.mapNotNull { getEditorForFile(it) }
		editors.forEach { it.releaseLanguage() }
		editors.forEach { it.reloadLanguage() }
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onPreferenceChanged(event: PreferenceChangeEvent) {
		if (event.key == EditorPreferences.FONT_SIZE) {
			pluginTextScaler.onEditorFontScaleChanged(EditorPreferences.editorFontScale)
		}
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onPluginCrashed(event: PluginCrashedEvent) {
		if (event.wasDisabled) {
			tearDownDisabledPluginContributions(event.pluginId)
		}
		showPluginCrashDialog(event)
	}

	private fun showPluginCrashDialog(event: PluginCrashedEvent) {
		if (isFinishing || isDestroyed) return
		val message =
			if (event.wasDisabled) {
				getString(string.msg_plugin_crash_disabled, event.pluginName)
			} else {
				getString(string.msg_plugin_crash, event.pluginName, event.crashCount)
			}
		val builder =
			newMaterialDialogBuilder(this)
				.setTitle(string.title_plugin_crashed)
			.setMessage(message)
			.setPositiveButton(string.dismiss, null)
			.setNeutralButton(string.cd_plugin_crash_view_logs) { _, _ ->
				showPluginCrashLog(event)
			}.apply {
				if (event.wasDisabled) {
					setNegativeButton(string.plugin_manager) { _, _ ->
						startActivity(Intent(this@EditorHandlerActivity, PluginManagerActivity::class.java))
					}
				}
			}
		showAboveFloatingWindows(builder.create())
	}

	/** A floating window would hide a plain dialog, and a plugin can crash inside one. */
	private fun showAboveFloatingWindows(dialog: Dialog) {
		raisedDialogs.removeAll { !it.isShowing }
		if (OverlayDialogs.show(dialog)) raisedDialogs.add(dialog)
	}

	/** Raised dialogs do not belong to this activity's window, so nothing else dismisses them with it. */
	private val raisedDialogs = mutableListOf<Dialog>()

	private fun showPluginCrashLog(event: PluginCrashedEvent) {
		val dialog =
			newMaterialDialogBuilder(this)
				.setTitle(getString(string.title_plugin_crash_log, event.pluginName))
				.setMessage(event.stackTrace)
				.setPositiveButton(string.close, null)
				.setNeutralButton(string.copy, null)
				.create()
		showAboveFloatingWindows(dialog)
		dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
		// Replaces the default listener, which would close the log after copying.
		dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
			val report = "${event.pluginName} (${event.pluginId})\n${event.stackTrace}"
			getSystemService(ClipboardManager::class.java)
				.setPrimaryClip(ClipData.newPlainText(event.pluginName, report))
			flashSuccess(string.copied)
		}
	}

	private fun registerPluginActions() {
		EditorActivityActions.register(this)
		EditorSidebarActions.registerActions(this)
		(supportFragmentManager.findFragmentById(R.id.drawer_sidebar) as? EditorSidebarFragment)
			?.let(EditorSidebarActions::setup)
	}

	private fun tearDownDisabledPluginContributions(pluginId: String) {
		runCatching {
			val pluginManager = IDEApplication.getPluginManager() ?: return
			val tabManager = PluginEditorTabManager.getInstance()
			pluginTabs.openTabIds
				.filter { tabManager.getPluginIdForTab(it) == pluginId }
				.forEach { pluginTabs.close(pluginTabs.positionOf(it)) }
			tabManager.loadPluginTabs(pluginManager)
			registerPluginActions()
			invalidateOptionsMenu()
		}.onFailure { log.error("Failed to remove the contributions of plugin {}", pluginId, it) }
	}

	override fun preDestroy() {
		super.preDestroy()
		if (pluginEditorProvider != null) {
			IDEApplication.getPluginManager()?.setEditorProvider(null)
			pluginEditorProvider?.dispose()
			pluginEditorProvider = null
		}
		if (didCompleteLiveOnCreate) {
			TSLanguageRegistry.instance.destroy()
		}
		editorViewModel.removeAllFiles()
	}

	private val floatingTabController by lazy {
		dev.mutwakil.androidide.editor.floating
			.IdeFloatingTabController(this)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		mBuildEventListener.setActivity(this)
		// Must be in place before the fragment manager recreates any plugin fragment.
		supportFragmentManager.fragmentFactory = PluginFragmentFactory(supportFragmentManager.fragmentFactory)
		supportFragmentManager.registerFragmentLifecycleCallbacks(pluginTextScalerCallbacks, true)
		super.onCreate(savedInstanceState)

		if (isFinishing) {
			return
		}

		didCompleteLiveOnCreate = true
		reloadKeymap(keymapStore)
		pluginTabs.removeStaleFragments()
		pluginEditorProvider =
			EditorProviderImpl(this).also { provider ->
				IDEApplication.getPluginManager()?.setEditorProvider(provider)
			}

		ActionContextProvider.setActivity(this)

		floatingTabController.start()

		editorViewModel._displayedFile.observe(this) {
			this.content.editorContainer.displayedChild = it
			EditorEvents.notifyFileChanged(editorViewModel.getCurrentFile())
		}
		editorViewModel._startDrawerOpened.observe(this) { opened ->
			this.binding.editorDrawerLayout.apply {
				if (opened) openDrawer(GravityCompat.START) else closeDrawer(GravityCompat.START)
			}
		}

		// A swipe, Back or the hamburger closes the drawer without touching the flag, and a stale
		// true would reopen it on recreation. Written only on a change, so the observer above
		// does not close the drawer again.
		binding.editorDrawerLayout.addDrawerListener(
			object : DrawerLayout.SimpleDrawerListener() {
				override fun onDrawerClosed(drawerView: View) {
					if (editorViewModel.startDrawerOpened) {
						editorViewModel.startDrawerOpened = false
					}
				}
			},
		)

		editorViewModel._filesModified.observe(this) { invalidateOptionsMenu() }
		editorViewModel._filesSaving.observe(this) { invalidateOptionsMenu() }

		editorViewModel.observeFiles(this) {
			// rewrite the cached files index if there are any opened files
			val currentFile =
				(getCurrentEditor()?.editor?.file ?: it?.lastOrNull())?.absolutePath
					?: run {
						editorViewModel.writeOpenedFiles(null)
						editorViewModel.openedFilesCache = null
						return@observeFiles
					}
			getOpenedFiles().also {
				val cache = OpenedFilesCache(currentFile, it)
				editorViewModel.writeOpenedFiles(cache)
				editorViewModel.openedFilesCache = cache
			}
		}

		executeAsync {
			TSLanguageRegistry.instance.registerIfNeeded(JavaLanguage.TS_TYPE, JavaLanguage.FACTORY)
			TSLanguageRegistry.instance.registerIfNeeded(KotlinLanguage.TS_TYPE_KT, KotlinLanguage.FACTORY)
			TSLanguageRegistry.instance.registerIfNeeded(KotlinLanguage.TS_TYPE_KTS, KotlinLanguage.FACTORY)
			TSLanguageRegistry.instance.registerIfNeeded(LogLanguage.TS_TYPE, LogLanguage.FACTORY)
			TSLanguageRegistry.instance.registerIfNeeded(JsonLanguage.TS_TYPE, JsonLanguage.FACTORY)
			TSLanguageRegistry.instance.registerIfNeeded(XMLLanguage.TS_TYPE, XMLLanguage.FACTORY)
			PluginLanguageSupport.registerGrammars()
			IDEColorSchemeProvider.initIfNeeded()
		}
	}

	override fun onPause() {
		super.onPause()
		// Record timestamps for all currently open files before saving the cache
		val openFiles = editorViewModel.getOpenedFiles()
		lifecycleScope.launch(Dispatchers.IO) {
			openFiles.forEach { file ->
				// Note: Using the file's absolutePath as the key
				fileTimestamps[file.absolutePath] = file.lastModified()
			}
		}
		// if the user manually closes the project, this will be true
		// in this case, don't overwrite the already saved cache
		if (!isOpenedFilesSaved.get()) {
			saveOpenedFiles()
			pluginTabs.save()
		}
	}

	override fun undockFileTab(fileIndex: Int) {
		floatingTabController.undock(fileIndex)
	}

	override fun onResume() {
		super.onResume()
		ActionContextProvider.setActivity(this)
		isOpenedFilesSaved.set(false)
		// Picks up keymap edits made outside the IDE's editor, such as from the terminal.
		reloadKeymap(keymapStore)
		reloadChangedPluginLanguages()
		checkForExternalFileChanges()
	}

	/**
	 * Reloads disk content into an open editor only when the file changed on disk since the last
	 * [onPause] snapshot **and** the in-memory buffer is still clean ([CodeEditorView.isModified] is
	 * false). A clean buffer may still have undo history after [IDEEditor.markUnmodified] / save; we
	 * reload anyway so external edits are not ignored. Never replaces buffers with unsaved edits.
	 *
	 * @param ignoreTimes Also reloads files whose timestamp is not newer, as after an operation of git.
	 */
	fun checkForExternalFileChanges(ignoreTimes: Boolean = false) {
		val openFiles = editorViewModel.getOpenedFiles()
		if (openFiles.isEmpty() || (fileTimestamps.isEmpty() && !ignoreTimes)) return

		lifecycleScope.launch(Dispatchers.IO) {
			openFiles.forEach { file ->
				val lastKnownTimestamp = fileTimestamps[file.absolutePath] ?: 0L
				val currentTimestamp = file.lastModified()

				if (currentTimestamp > lastKnownTimestamp || ignoreTimes) {
					val newContent = runCatching { file.readText() }.getOrNull() ?: return@forEach
					withContext(Dispatchers.Main) {
						val editorView = getEditorForFile(file) ?: return@withContext
						if (editorView.isModified) return@withContext
						val ideEditor = editorView.editor ?: return@withContext

						// Setting the same text again would lose the cursor and the undo history
						if (ideEditor.text.toString() != newContent) ideEditor.setText(newContent)
						editorView.markAsSaved()
						fileTimestamps[file.absolutePath] = currentTimestamp
						updateTabs()
					}
				}
			}
		}
	}

	override fun saveOpenedFiles() {
		// A selected plugin tab leaves no current editor; that must not discard the open files.
		val selected = getCurrentEditor()?.editor?.file ?: editorViewModel.getOpenedFiles().lastOrNull()
		writeOpenedFilesCache(getOpenedFiles(), selected)
	}

	private fun writeOpenedFilesCache(
		openedFiles: List<OpenedFile>,
		selectedFile: File?,
	) {
		if (selectedFile == null || openedFiles.isEmpty()) {
			editorViewModel.writeOpenedFiles(null)
			editorViewModel.openedFilesCache = null
			log.debug("[onPause] No opened files. Opened files cache reset to null.")
			isOpenedFilesSaved.set(true)
			return
		}

		val cache = OpenedFilesCache(selectedFile = selectedFile.absolutePath, allFiles = openedFiles)

		editorViewModel.writeOpenedFiles(cache)
		editorViewModel.openedFilesCache = if (!isDestroying) cache else null
		log.debug("[onPause] Opened files cache reset to {}", editorViewModel.openedFilesCache)
		isOpenedFilesSaved.set(true)
	}

	override fun onStart() {
		super.onStart()
		// The event is missed while another activity, such as the preferences, is in front.
		pluginTextScaler.onEditorFontScaleChanged(EditorPreferences.editorFontScale)

		try {
			editorViewModel.getOrReadOpenedFilesCache { cache ->
				onReadOpenedFilesCache(cache)
				pluginTabs.restore()
			}
			editorViewModel.openedFilesCache = null
		} catch (err: Throwable) {
			log.error("Failed to reopen recently opened files", err)
		}
	}

	private fun onReadOpenedFilesCache(cache: OpenedFilesCache?) {
		cache ?: return
		cache.allFiles.forEach { file ->
			openFile(File(file.filePath), file.selection)
		}
		openFile(File(cache.selectedFile))
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		prepareOptionsMenu(menu)
		return true
	}

	@SuppressLint("RestrictedApi")
	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		if (menu is MenuBuilder) {
			menu.setOptionalIconsVisible(true)
		}

		val data = createToolbarActionData()
		getInstance().fillMenu(FillMenuParams(data, EDITOR_TOOLBAR, menu))
		return true
	}

	open fun prepareOptionsMenu(menu: Menu) {
		val data = createToolbarActionData()
		val actions = getInstance().getActions(EDITOR_TOOLBAR)
		val hiddenIds =
			PluginBuildActionManager.getInstance().getHiddenActionIds() + PluginUiActionManager.getHiddenActionIds()
		actions.forEach { (_, action) ->
			menu.findItem(action.itemId)?.let { item ->
				action.prepare(data)

				item.isVisible = action.visible && action.id !in hiddenIds
				item.isEnabled = action.enabled
				item.title = action.label

				item.icon =
					action.icon?.apply {
						colorFilter = action.createColorFilter(data)
						alpha = if (action.enabled) 255 else 76
					}

				var showAsAction = action.getShowAsActionFlags(data)
				if (showAsAction == -1) {
					showAsAction =
						if (action.icon != null) {
							MenuItem.SHOW_AS_ACTION_IF_ROOM
						} else {
							MenuItem.SHOW_AS_ACTION_NEVER
						}
				}

				if (!action.enabled) {
					showAsAction = MenuItem.SHOW_AS_ACTION_NEVER
				}

				item.setShowAsAction(showAsAction)

				action.createActionView(data)?.let { item.actionView = it }
			}
		}
		content.editorToolbar.updateMenuDisplay()
	}

	private fun createToolbarActionData(): ActionData {
		val data = ActionData()
		val currentEditor = getCurrentEditor()

		data.put(Context::class.java, this)
		data.put(CodeEditorView::class.java, currentEditor)

		if (currentEditor != null) {
			data.put(IDEEditor::class.java, currentEditor.editor)
			data.put(File::class.java, currentEditor.file)
		}
		return data
	}

	override fun getCurrentEditor(): CodeEditorView? =
		if (editorViewModel.getCurrentFileIndex() != -1) {
			getEditorAtIndex(editorViewModel.getCurrentFileIndex())
		} else {
			null
		}

	override fun getEditorAtIndex(index: Int): CodeEditorView? = _binding?.content?.editorContainer?.getChildAt(index) as? CodeEditorView

	override fun onMetricsCarouselUndockRequested() {
		floatingTabController.floatMetricsCarousel(
			controller = metricsCarousel,
			title = getString(string.metrics_carousel_window_title),
		) { setMetricsCarouselUndocked(true) }
	}

	override fun onMetricsCarouselRedockRequested() {
		floatingTabController.redockMetricsCarousel()
	}

	override fun isMetricsCarouselUndocked(): Boolean = DockingManager.isFloating(MetricsCarouselDockableContent.ID)

	override fun closeFloatingMetricsCarousel() {
		DockingManager.close(MetricsCarouselDockableContent.ID)
	}

	/** The floating carousel has closed or re-docked; put the editor's own carousel back. */
	fun onFloatingMetricsCarouselGone() {
		setMetricsCarouselUndocked(false)
	}

	/** [openFile] for callers that cannot take the view as a return value, such as plugins. */
	fun openFileAsync(
		file: File,
		selection: Range? = null,
		onResult: (CodeEditorView?) -> Unit,
	) {
		lifecycleScope.launch {
			onResult(openFile(file, selection))
		}
	}

	/**
	 * Saves the buffer for [file] whichever tab has focus, and reports whether its content is on
	 * disk. [outcome] is set inside the non-cancellable section, so it stays truthful for a caller
	 * whose timeout elapses during the write.
	 */
	internal suspend fun saveFileResult(
		file: File,
		outcome: AtomicReference<FileSaveOutcome> = AtomicReference(FileSaveOutcome.FAILED),
	): Boolean {
		try {
			withContext(Dispatchers.Main.immediate + NonCancellable) {
				val index = findIndexOfEditorByFile(file)
				val view = if (index < 0) null else getEditorAtIndex(index)
				when {
					view == null -> {
						outcome.set(FileSaveOutcome.NOT_OPEN)
					}

					!view.isModified && file.exists() -> {
						outcome.set(FileSaveOutcome.ALREADY_CLEAN)
					}

					else -> {
						val result = SaveResult()
						performFileSave { saveResultInternal(index, result) }
						val written = !view.isModified && file.exists()
						outcome.set(if (written) FileSaveOutcome.WRITTEN else FileSaveOutcome.FAILED)
						// The same follow-ups the UI save paths run.
						if (written && result.gradleSaved) editorViewModel.isSyncNeeded = true
						if (written && result.xmlSaved) ProjectManagerImpl.getInstance().generateSources()
					}
				}
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.error("Failed to save {}", file.name, e)
			outcome.set(FileSaveOutcome.FAILED)
		}
		return outcome.get().reachedDisk
	}

	override fun openFileAndSelect(
		file: File,
		selection: Range?,
	) {
		openFile(file, selection)

		getEditorForFile(file)?.editor?.also { editor ->
			editor.postInLifecycle {
				if (selection == null) {
					editor.setSelection(0, 0)
					return@postInLifecycle
				}

				editor.validateRange(selection)
				editor.setSelection(selection)
			}
		}
	}

	override fun openFile(
		file: File,
		selection: Range?,
	): CodeEditorView? {
		val range = selection ?: Range.NONE
		if (ImageUtils.isImage(file)) {
			openImage(this, file)
			return null
		}

		val index = openFileAndGetIndex(file, range)
		val tab = content.tabs.getTabAt(index)
		if (tab != null && index >= 0 && !tab.isSelected) {
			tab.select()
		}

		editorViewModel.startDrawerOpened = false
		editorViewModel.displayedFileIndex = index

		return try {
			getEditorAtIndex(index)
		} catch (th: Throwable) {
			log.error("Unable to get editor fragment at opened file index {}", index, th)
			null
		}
	}

	override fun openFileAndGetIndex(
		file: File,
		selection: Range?,
	): Int {
		val openedFileIndex = findIndexOfEditorByFile(file)
		if (openedFileIndex != -1) {
			return openedFileIndex
		}

		if (!file.exists()) {
			return -1
		}

		// A plugin may open this file type itself, for example in its own tab.
		if (IDEApplication.getPluginManager()?.delegateFileOpen(file) == true) {
			return -1
		}

		val position = editorViewModel.getOpenedFileCount()

		log.info("Opening file at index {} file:{}", position, file)

		val editor = CodeEditorView(this, file, selection!!)
		editor.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

		// Before the plugin tabs, so the position stays equal to the file index.
		content.editorContainer.addView(editor, position)
		content.tabs.addTab(content.tabs.newTab(), position)

		editorViewModel.addFile(file)
		IDEApplication.getPluginManager()?.notifyFileOpened(file)
		editorViewModel.setCurrentFile(position, file)

		updateTabs()

		onFileLoaded(editor, file)

		return position
	}

	override fun getEditorForFile(file: File): CodeEditorView? {
		for (i in 0 until editorViewModel.getOpenedFileCount()) {
			val editor = content.editorContainer.getChildAt(i) as? CodeEditorView
			if (file == editor?.file) return editor
		}
		return null
	}

	override fun findIndexOfEditorByFile(file: File?): Int {
		if (file == null) {
			log.error("Cannot find index of a null file.")
			return -1
		}

		for (i in 0 until editorViewModel.getOpenedFileCount()) {
			val opened: File = editorViewModel.getOpenedFile(i)
			if (opened == file) {
				return i
			}
		}

		return -1
	}

	override fun saveAllAsync(
		notify: Boolean,
		requestSync: Boolean,
		processResources: Boolean,
		progressConsumer: ((Int, Int) -> Unit)?,
		runAfter: ((Boolean) -> Unit)?,
	) {
		// Not lifecycleScope: NonCancellable protects the body only once it has started running, and
		// a launch on the IO dispatcher can still be queued when onDestroy() cancels the activity's
		// scope -- in which case the body never starts and runAfter never runs, losing a confirmed
		// deep-link project switch exactly as if the guard that used to skip it were still there
		// (found in review). The application scope has no such window. The activity is retained for
		// the duration of the save, which is what NonCancellable already implied.
		//
		// That retention is real and deliberate: this lambda captures the activity, so a save still in
		// flight after onDestroy holds the binding, the tabs and every editor buffer alive from an
		// app-lifetime root -- tens of MB with many files open, and indefinitely if a write blocks on
		// stuck SAF/FUSE storage. The narrower design is to move only what must outlive the activity
		// (arming pendingDeepLinkOpen, a ~200-byte request) off the activity, and leave the save on
		// lifecycleScope. That is a restructure of this method's contract with its callers, not a
		// tweak, so it is left as a known cost rather than half-done here.
		appScope.launch(Dispatchers.IO) {
			// The whole body -- not just saveAll() -- runs NonCancellable. onDestroy() cancels the
			// activity's Job as soon as it runs; leaving NonCancellable partway through (e.g.
			// right before invoking runAfter) would let that cancellation surface at the next
			// suspension point and drop runAfter entirely instead of running it. Callers rely on it
			// always running (e.g. confirmProjectClose's onClosed, which arms a pending deep-link
			// project switch and would otherwise vanish with no error if this activity is torn down
			// while the save is still in flight).
			withContext(NonCancellable) {
				val saveSucceeded =
					try {
						saveAll(notify, requestSync, processResources, progressConsumer)
						true
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						// A write failure here (e.g. CodeEditorView.save()'s IOException) must not skip
						// runAfter below -- callers rely on it always running to know the save attempt is
						// over, successful or not (e.g. confirmProjectClose's confirmCloseInProgress guard,
						// which would otherwise stay stuck true and permanently block closing this activity).
						log.error("saveAll failed", e)
						false
					}
				withContext(Dispatchers.Main) {
					// NonCancellable above means this whole block, including this Main-dispatcher hop,
					// keeps running even after onDestroy() -- unlike before this method wrapped the
					// entire body in NonCancellable, when that hop was simply dropped on teardown.
					//
					// runAfter is invoked unconditionally, teardown included. A liveness check here used
					// to skip it wholesale, which silently dropped the *non-UI* half of a callback's
					// work: confirmProjectClose's onClosed arms a process-wide pending deep-link switch
					// (ADFA-5067) that has to outlive this instance, so losing it means a confirmed
					// "Save and close" never opens the project the link asked for, with nothing logged.
					// Each callback decides for itself what needs a live window -- see the teardown
					// branches at the two call sites in this file.
					runAfter?.invoke(saveSucceeded)
				}
			}
		}
	}

	override fun onDestroy() {
		raisedDialogs.filter { it.isShowing }.forEach { it.dismiss() }
		raisedDialogs.clear()
		super.onDestroy()
		ActionContextProvider.clearActivity(this)
	}

	/**
	 * Adds a one-time listener that will be invoked when the current build process finishes.
	 * The listener will be automatically removed after being called.
	 */
	fun addOneTimeBuildResultListener(listener: Consumer<BuildResult>) {
		singleBuildListeners.add(listener)
	}

	fun removeOneTimeBuildResultListener(listener: Consumer<BuildResult>) {
		singleBuildListeners.remove(listener)
	}

	/**
	 * Called by [EditorBuildEventListener] to notify all registered listeners of the build result.
	 */
	fun notifyBuildResult(result: BuildResult) {
		// Ensure this runs on the main thread if UI updates are needed from listeners
		runOnUiThread {
			singleBuildListeners.forEach { it.accept(result) }
			singleBuildListeners.clear()
		}
	}

	override suspend fun saveAll(
		notify: Boolean,
		requestSync: Boolean,
		processResources: Boolean,
		progressConsumer: ((Int, Int) -> Unit)?,
	): Boolean {
		val result = saveAllResult(progressConsumer)

		// don't bother to switch the context if we don't need to
		if (notify || (result.gradleSaved && requestSync)) {
			withContext(Dispatchers.Main) {
				if (notify) {
					flashSuccess(string.all_saved)
				}

				if (result.gradleSaved && requestSync) {
					editorViewModel.isSyncNeeded = true
				}
			}
		}

		if (processResources) {
			ProjectManagerImpl.getInstance().generateSources()
		}

		return result.gradleSaved
	}

	override suspend fun saveAllResult(progressConsumer: ((Int, Int) -> Unit)?): SaveResult {
		return performFileSave {
			val result = SaveResult()
			KotlinStubService.saveBatch { onSaved ->
				for (i in 0 until editorViewModel.getOpenedFileCount()) {
					if (saveResultInternal(i, result)) {
						getEditorAtIndex(i)?.file?.let(onSaved)
					}
					progressConsumer?.invoke(i + 1, editorViewModel.getOpenedFileCount())
				}
			}

			return@performFileSave result
		}
	}

	override suspend fun saveResult(
		index: Int,
		result: SaveResult,
	) {
		performFileSave {
			saveResultInternal(index, result)
		}
	}

	private suspend fun saveResultInternal(
		index: Int,
		result: SaveResult,
	): Boolean {
		if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
			return false
		}

		val frag = getEditorAtIndex(index) ?: return false
		val fileName = frag.file?.name ?: return false

		run {
			// Must be called before frag.save()
			// Otherwise, it'll always return false
			val modified = frag.isModified
			if (!frag.save()) {
				return false
			}

			val isGradle = fileName.endsWith(".gradle") || fileName.endsWith(".gradle.kts")
			val isXml: Boolean = fileName.endsWith(".xml")
			if (!result.gradleSaved) {
				result.gradleSaved = modified && isGradle
			}

			if (!result.xmlSaved) {
				result.xmlSaved = modified && isXml
			}
		}

		val hasUnsaved = hasUnsavedFiles()

		withContext(Dispatchers.Main) {
			editorViewModel.areFilesModified = hasUnsaved

			// set tab as unmodified
			val tab = content.tabs.getTabAt(index) ?: return@withContext
			if (tab.text!!.startsWith('*')) {
				tab.text = tab.text!!.substring(startIndex = 1)
			}
		}

		return true
	}

	private fun hasUnsavedFiles() =
		editorViewModel.getOpenedFiles().any { file ->
			getEditorForFile(file)?.isModified == true
		}

	/**
	 * Like [hasUnsavedFiles], but excludes files [CodeEditorView.save] never actually writes (an
	 * [ARCHIVE_EXTENSIONS] extension, opened read-only) -- those can never leave the "modified"
	 * state through a save, so counting them as a save failure would block "Save and close" forever.
	 *
	 * @param files The files to check -- defaults to every currently open file, appropriate for a
	 * whole-project close like [confirmProjectClose]. A narrower close (e.g. [closeFile]'s single
	 * tab, via [notifyFilesUnsaved]) must scope this to just the file(s) actually being closed, or
	 * an unrelated, still-open file's save failure would block a close it has nothing to do with.
	 */
	private fun hasFilesThatFailedToSave(files: List<File> = editorViewModel.getOpenedFiles()): Boolean {
		// Fail closed once the view binding is gone. [getEditorForFile] resolves through
		// contentOrNull and returns null for EVERY file the moment it is null, so the per-file test
		// below would report "nothing failed" for a whole set of genuinely modified buffers. Every
		// caller uses this to decide whether it is safe to close, discard or commit, so an answer
		// that cannot be computed must read as "unsafe" -- the direction the ViewModel-backed
		// areFilesModified this replaced happened to fail in.
		//
		// areFilesModified is the fallback rather than a bare `true` because it is retained across
		// activity recreation and is only ever recomputed while the binding is alive (see
		// saveResult's contentOrNull-guarded block), so it holds the last state actually observed
		// rather than a stale-by-construction guess. It is coarser -- one flag for all open files,
		// not per-file -- which can over-report for a narrowed [files] set; over-reporting blocks a
		// close, under-reporting loses the buffer.
		contentOrNull ?: return editorViewModel.areFilesModified
		return files.any { file ->
			getEditorForFile(file)?.isModified == true && file.extension.lowercase() !in ARCHIVE_EXTENSIONS
		}
	}

	private suspend inline fun <T : Any?> performFileSave(crossinline action: suspend () -> T): T {
		setFilesSaving(true)
		try {
			return action()
		} finally {
			setFilesSaving(false)
		}
	}

	private suspend fun setFilesSaving(saving: Boolean) {
		withContext(Dispatchers.Main.immediate) {
			editorViewModel.areFilesSaving = saving
		}
	}

	override fun areFilesModified(): Boolean = editorViewModel.areFilesModified

	override fun hasUnsavedWritableFiles(): Boolean = hasFilesThatFailedToSave()

	override fun areFilesSaving(): Boolean = editorViewModel.areFilesSaving

	override fun closeFile(
		index: Int,
		runAfter: () -> Unit,
	) {
		if (pluginTabs.close(index)) {
			runAfter()
			return
		}

		if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
			log.error("Invalid file index. Cannot close.")
			return
		}

		val opened = editorViewModel.getOpenedFile(index)
		log.info("Closing file: {}", opened)

		val editor = getEditorAtIndex(index)
		if (editor?.isModified == true) {
			log.info("File has been modified: {}", opened)
			notifyFilesUnsaved(listOf(editor)) {
				closeFile(index, runAfter)
			}
			return
		}

		editor?.close() ?: run {
			log.error("Cannot save file before close. Editor instance is null")
		}

		IDEApplication.getPluginManager()?.notifyFileClosed(opened)
		editorViewModel.removeFile(index)
		content.apply {
			tabs.removeTabAt(index)
			editorContainer.removeViewAt(index)
		}
		updateEditorVisibility()
		EditorEvents.notifyFileClosed(opened)

		editorViewModel.areFilesModified = hasUnsavedFiles()

		updateTabs()
		runAfter()
	}

	override fun closeOthers() {
		if (editorViewModel.getOpenedFileCount() == 0) {
			return
		}

		val unsavedFiles =
			editorViewModel
				.getOpenedFiles()
				.map(::getEditorForFile)
				.filter { it != null && it.isModified }

		if (unsavedFiles.isNotEmpty()) {
			notifyFilesUnsaved(unsavedFiles) { closeOthers() }
			return
		}

		val file = editorViewModel.getCurrentFile()
		var index = 0

		// keep closing the file at index 0
		// if openedFiles[0] == file, then keep closing files at index 1
		while (editorViewModel.getOpenedFileCount() != 1) {
			val editor = getEditorAtIndex(index)

			if (editor == null) {
				log.error("Unable to save file at index {}", index)
				continue
			}

			// Index of files changes as we keep close files
			// So we compare the files instead of index
			if (file != editor.file) {
				closeFile(index)
			} else {
				index = 1
			}
		}
	}

	override fun closeAll(runAfter: () -> Unit) {
		val count = editorViewModel.getOpenedFileCount()
		val unsavedFiles =
			editorViewModel
				.getOpenedFiles()
				.map(this::getEditorForFile)
				.filter { it != null && it.isModified }

		if (unsavedFiles.isNotEmpty()) {
			// There are unsaved files
			notifyFilesUnsaved(unsavedFiles) { closeAll(runAfter) }
			return
		}

		// If there are NO unsaved files, just perform the close action directly.
		performCloseAllFiles()
		runAfter()
	}

	override fun getOpenedFiles() =
		editorViewModel.getOpenedFiles().mapNotNull {
			val editor = getEditorForFile(it)?.editor ?: return@mapNotNull null
			OpenedFile(it.absolutePath, editor.cursorLSPRange)
		}

	override fun doConfirmProjectClose() {
		confirmProjectClose()
	}

	private fun performCloseAllFiles() {
		// Close all open file editors
		val fileCount = editorViewModel.getOpenedFileCount()
		for (i in 0 until fileCount) {
			getEditorAtIndex(i)?.close()
		}

		editorViewModel.getOpenedFiles().toList().forEach {
			IDEApplication.getPluginManager()?.notifyFileClosed(it)
		}
		closeAllPluginTabs()
		editorViewModel.removeAllFiles()
		content.apply {
			tabs.removeAllTabs()
			editorContainer.removeAllViews()
		}
	}

	/** Closes the project with its floating windows, which would otherwise outlive it. */
	private fun closeProject(saveFloatingFiles: Boolean) {
		performCloseAllFiles()
		lifecycleScope.launch {
			floatingTabController.closeAll(save = saveFloatingFiles)
			finish()
		}
	}

	private fun confirmProjectClose() {
		val builder = newMaterialDialogBuilder(this)
		builder.setTitle(string.title_confirm_project_close)
		builder.setMessage(string.msg_confirm_project_close)

		builder.setNegativeButton(string.cancel_project_text, null)

		// OPTION 1: Close without saving
		builder.setNeutralButton(string.close_without_saving) { dialog, _ ->
			dialog.dismiss()

			for (i in 0 until editorViewModel.getOpenedFileCount()) {
				(content.editorContainer.getChildAt(i) as? CodeEditorView)?.editor?.markUnmodified()
			}

			closeProject(saveFloatingFiles = false)
		}

		// OPTION 2: Save and close
		builder.setPositiveButton(string.save_and_close) { dialog, _ ->
			dialog.dismiss()

			saveAllAsync(notify = false) { succeeded ->
				// On appScope, like the save before it, so that the files are written even if this activity goes away.
				appScope.launch(Dispatchers.Main.immediate) {
					// Before the check below: once the project closes, an edit that could not be saved is lost.
					val floatingSaved = floatingTabController.saveAll()
					if (isFinishing || isDestroyed) return@launch
					if (!succeeded || !floatingSaved || hasFilesThatFailedToSave()) {
						flashError(getString(string.save_failed))
						return@launch
					}
					GeneralPreferences.lastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
					closeProject(saveFloatingFiles = true)
				}
			}
		}

		builder.show()
	}

	private fun notifyFilesUnsaved(
		unsavedEditors: List<CodeEditorView?>,
		invokeAfter: Runnable,
	) {
		if (isDestroying) {
			// Do not show unsaved files dialog if the activity is being destroyed
			// TODO Use a service to save files and to avoid file content loss
			for (editor in unsavedEditors) {
				editor?.markUnmodified()
			}
			invokeAfter.run()
			return
		}

		val mapped = unsavedEditors.mapNotNull { it?.file?.absolutePath }
		val builder =
			newYesNoDialog(
				context = this,
				title = getString(string.title_files_unsaved),
				message = getString(string.msg_files_unsaved, TextUtils.join("\n", mapped)),
				positiveClickListener = { dialog, _ ->
					dialog.dismiss()
					saveAllAsync(
						notify = true,
						runAfter = { succeeded ->
							runOnUiThread {
								// Nothing in this tail survives teardown usefully: flashError needs a live
								// window, and invokeAfter closes tabs on a binding that is going away. The
								// write itself already completed in saveAllAsync.
								if (isFinishing || isDestroyed) return@runOnUiThread
								// Matches confirmProjectClose's identical check: saveAllAsync's succeeded
								// only means saveAll() didn't throw, not that every file's write actually
								// landed (a silent per-file failure, e.g. disk full, leaves isModified
								// true without succeeded going false) -- proceeding to invokeAfter (which
								// closes/discards these files) on that alone risks silent data loss.
								// Scoped to unsavedEditors (not every open file, unlike confirmProjectClose's
								// whole-project close) -- this call can be for a single tab (closeFile), and
								// an unrelated, still-open file's save failure must not block it.
								if (!succeeded || hasFilesThatFailedToSave(unsavedEditors.mapNotNull { it?.file })) {
									flashError(getString(string.save_failed))
									return@runOnUiThread
								}
								invokeAfter.run()
							}
						},
					)
				},
			) { dialog, _ ->
				dialog.dismiss()
				// Mark all the files as saved, then try to close them all
				for (editor in unsavedEditors) {
					editor?.markAsSaved()
				}
				invokeAfter.run()
			}
		builder.show()
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onFileRenamed(event: FileRenameEvent) {
		val index = findIndexOfEditorByFile(event.file)
		if (index < 0 || index >= content.tabs.tabCount) {
			return
		}

		val editor = getEditorAtIndex(index) ?: return
		editorViewModel.updateFile(index, event.newFile)
		editor.updateFile(event.newFile)

		updateTabs()
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onKeymapFileSaved(event: DocumentSaveEvent) {
		if (event.savedFile == keymapStore.userFile()?.toPath()) {
			reloadKeymap(keymapStore)
		}
	}

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onDocumentChange(event: DocumentChangeEvent) {
		// update content modification status
		editorViewModel.areFilesModified = true

		val index = findIndexOfEditorByFile(event.file.toFile())
		if (index == -1) {
			return
		}

		val tab = content.tabs.getTabAt(index)!!
		if (tab.text?.startsWith('*') == true) {
			return
		}

		// mark as modified
		tab.text = "*${tab.text}"
	}

	private fun updateTabs() {
		editorActivityScope.launch {
			val files = editorViewModel.getOpenedFiles()
			val dupliCount = mutableMapOf<String, Int>()
			val names = MutableIntObjectMap<Pair<String, Int>>()
			val nameBuilder = UniqueNameBuilder<File>("", File.separator)

			files.forEach {
				var count = dupliCount[it.name] ?: 0
				dupliCount[it.name] = ++count
				nameBuilder.addPath(it, it.path)
			}

			for (index in 0 until content.tabs.tabCount) {
				val file = files.getOrNull(index) ?: continue
				val count = dupliCount[file.name] ?: 0

				val isModified = getEditorAtIndex(index)?.isModified ?: false
				var name = if (count > 1) nameBuilder.getShortPath(file) else file.name
				if (isModified) {
					name = "*$name"
				}

				names[index] = name to FileIcons.of(file.name, file.isDirectory)
			}

			withContext(Dispatchers.Main) {
				names.forEach { index, (name, iconId) ->
					val tab = content.tabs.getTabAt(index) ?: return@forEach
					tab.icon = ResourcesCompat.getDrawable(resources, iconId, theme)?.let(::FileTabIcon)
					tab.text = name
				}
			}
		}
	}

	private companion object {
		private const val MENU_CLOSE_PLUGIN_TAB = 1
		private const val MENU_UNDOCK_PLUGIN_TAB = 2
	}
}

/** An icon with its own colors. The tabs tint the icons that they get, which is right for those of plugins. */
private class FileTabIcon(
	icon: Drawable,
) : DrawableWrapperCompat(icon) {
	override fun setTintList(tint: ColorStateList?) = Unit

	override fun setTint(tintColor: Int) = Unit
}

private fun dismissible(
	showing: () -> Boolean,
	close: () -> Unit,
): Dismissible =
	object : Dismissible {
		override val isShowing: Boolean
			get() = showing()

		override fun dismiss() {
			close()
		}
	}
