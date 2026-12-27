package dev.mutwakil.androidide.layouteditor.activities

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.GravityCompat
import androidx.core.view.isEmpty
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.blankj.utilcode.util.ToastUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashInfo
import dev.mutwakil.androidide.utils.getCreatedTime
import dev.mutwakil.androidide.utils.getLastModifiedTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.mutwakil.androidide.layouteditor.BaseActivity
import dev.mutwakil.androidide.layouteditor.LayoutFile
import dev.mutwakil.androidide.layouteditor.ProjectFile
import dev.mutwakil.androidide.layouteditor.R
import dev.mutwakil.androidide.layouteditor.R.string
import dev.mutwakil.androidide.layouteditor.adapters.LayoutListAdapter
import dev.mutwakil.androidide.layouteditor.adapters.PaletteListAdapter
import dev.mutwakil.androidide.layouteditor.databinding.ActivityLayoutEditorBinding
import dev.mutwakil.androidide.layouteditor.editor.DesignEditor
import dev.mutwakil.androidide.layouteditor.editor.DeviceConfiguration
import dev.mutwakil.androidide.layouteditor.editor.DeviceSize
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import dev.mutwakil.androidide.layouteditor.editor.custom.PreviewBuild
import dev.mutwakil.androidide.layouteditor.editor.custom.PreviewBuildModel
import dev.mutwakil.androidide.layouteditor.editor.custom.ProjectViews
import dev.mutwakil.androidide.layouteditor.managers.DrawableManager
import dev.mutwakil.androidide.layouteditor.managers.IdManager.clear
import dev.mutwakil.androidide.layouteditor.managers.ProjectManager
import dev.mutwakil.androidide.layouteditor.managers.UndoRedoManager
import dev.mutwakil.androidide.layouteditor.tools.XmlLayoutGenerator
import dev.mutwakil.androidide.layouteditor.utils.BitmapUtil.createBitmapFromView
import dev.mutwakil.androidide.layouteditor.utils.Constants
import dev.mutwakil.androidide.layouteditor.utils.FileCreator
import dev.mutwakil.androidide.layouteditor.utils.FilePicker
import dev.mutwakil.androidide.layouteditor.utils.FileUtil
import dev.mutwakil.androidide.layouteditor.utils.SBUtils
import dev.mutwakil.androidide.layouteditor.utils.SBUtils.Companion.make
import dev.mutwakil.androidide.layouteditor.utils.Utils
import dev.mutwakil.androidide.layouteditor.utils.doubleArgSafeLet
import dev.mutwakil.androidide.layouteditor.views.CustomDrawerLayout
import java.io.File
import java.io.IOException
import dev.mutwakil.androidide.ui.themes.IThemeManager  

@SuppressLint("UnsafeOptInUsageError")
class EditorActivity : BaseActivity() {
	private lateinit var binding: ActivityLayoutEditorBinding

	private lateinit var drawerLayout: DrawerLayout
	private var actionBarDrawerToggle: ActionBarDrawerToggle? = null

	private lateinit var projectManager: ProjectManager
	private lateinit var project: ProjectFile

	private var undoRedo: UndoRedoManager? = null
	private var fileCreator: FileCreator? = null
	private var xmlPicker: FilePicker? = null

	private lateinit var layoutAdapter: LayoutListAdapter

	private val updateMenuIconsState: Runnable = Runnable { undoRedo!!.updateButtons() }
	private var originalProductionXml: String? = null
	private var originalDesignXml: String? = null
    private var currentLayoutBasePath: String? = null
	private var openedLayout: LayoutFile? = null
	private val previewBuilds by viewModels<PreviewBuildModel>()
	private var buildProgress: Dialog? = null

	private val onBackPressedCallback =
		object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				when {
					drawerLayout.isDrawerOpen(GravityCompat.START) ||
						drawerLayout.isDrawerOpen(
							GravityCompat.END,
						) -> {
						drawerLayout.closeDrawers()
					}

					!isProjectReady() -> {
						finishAfterTransition()
					}

					binding.editorLayout.isLayoutModified() -> {
						showSaveChangesDialog()
					}

					else -> {
						finishAfterTransition()
					}
				}
			}
		}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		init()
	}

	private fun init() {
		binding = ActivityLayoutEditorBinding.inflate(layoutInflater)
		IThemeManager.getInstance().applyTheme(this)

		setContentView(binding.root)
		setSupportActionBar(binding.topAppBar)
		onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

		projectManager = ProjectManager.instance

		projectManager.initManger(context = this)

		defineFileCreator()
		defineXmlPicker()
		setupDrawerLayout()
		setupStructureView()
		setupDrawerNavigationRail()
		setToolbarButtonOnClickListener(binding)
		observeBuild()

		// todo extract file_key to layouteditor constants and use it in both modules.
		// todo extract replace 0 date with actual value.
		// todo extract replace activity_main date with actual value.
		doubleArgSafeLet(
			intent.getStringExtra(Constants.EXTRA_KEY_FILE_PATH),
			intent.getStringExtra(Constants.EXTRA_KEY_LAYOUT_FILE_NAME),
		) { filePath, fileName ->
			supportActionBar?.title = getString(string.loading_project)
			lifecycleScope.launch {
				val createdAt = getCreatedTime(filePath).toString()
				val modifiedAt = getLastModifiedTime(filePath).toString()

				try {
					projectManager.openProject(
						ProjectFile(
							filePath,
							createdAt,
							modifiedAt,
							this@EditorActivity,
							mainLayoutName = fileName,
							layoutDirName = intent.getStringExtra(Constants.EXTRA_KEY_LAYOUT_DIR_NAME)
								?: ProjectFile.DEFAULT_LAYOUT_DIR
						)
					)
					project = projectManager.openedProject!!
					invalidateOptionsMenu()
					androidToDesignConversion(
						Uri.fromFile(File(projectManager.openedProject?.mainLayout?.path ?: "")),
					)

					supportActionBar?.title = project.name
					layoutAdapter = LayoutListAdapter(project)
					binding.editorLayout.setBackgroundColor(
						Utils.getSurfaceColor(this@EditorActivity)
					)
				} catch (e: Exception) {
					Log.e("EditorActivity", "Error loading project", e)
					Toast.makeText(
						this@EditorActivity,
						getString(string.msg_error_opening_project),
						Toast.LENGTH_SHORT
					).show()
					finish()
				}
			}
		} ?: showNothingDialog()
	}

	private fun defineXmlPicker() {
		xmlPicker =
			object : FilePicker(this) {
				override fun onPickFile(uri: Uri?) {
					val path = uri?.path
					if (path != null && path.endsWith(".xml")) {
						androidToDesignConversion(uri)
					} else {
						Toast
							.makeText(
								this@EditorActivity,
								getString(string.error_invalid_xml_file),
								Toast.LENGTH_SHORT,
							).show()
					}
				}
			}
	}

	private fun androidToDesignConversion(uri: Uri?) {
		if (uri == null) {
			Toast.makeText(
				this@EditorActivity,
				getString(string.error_invalid_xml_file),
				Toast.LENGTH_SHORT
			).show()
			return
		}

		lifecycleScope.launch {
			try {
				val fileName = FileUtil.getLastSegmentFromPath(uri.path ?: "")

				if (!fileName.endsWith(".xml", ignoreCase = true)) {
					Toast.makeText(
						this@EditorActivity,
						getString(string.error_invalid_xml_file),
						Toast.LENGTH_SHORT
					).show()
					return@launch
				}

				val xml = withContext(Dispatchers.IO) {
					FileUtil.readFromUri(uri, this@EditorActivity)
				} ?: run {
					make(binding.root, getString(string.error_failed_to_import))
						.setSlideAnimation()
						.showAsError()
					return@launch
				}

				val xmlConverted = withContext(Dispatchers.Default) {
					ConvertImportedXml(xml).getXmlConverted(this@EditorActivity)
				}

				if (xmlConverted == null) {
					make(binding.root, getString(string.error_failed_to_import))
						.setSlideAnimation()
						.showAsError()
					return@launch
				}

				val productionPath = project.layoutPath + fileName
				val designPath = project.layoutDesignPath + fileName
				withContext(Dispatchers.IO) {
					// Opening a layout of the project must not write to it.
					if (File(uri.path!!).canonicalPath != File(productionPath).canonicalPath) {
						if (!FileUtil.writeFile(productionPath, xml)) throw IOException("Cannot write $productionPath")
					}
					if (!FileUtil.writeFile(designPath, xmlConverted)) throw IOException("Cannot write $designPath")
				}

				openLayout(LayoutFile(productionPath, designPath))
				make(binding.root, getString(string.success_imported))
					.setFadeAnimation()
					.showAsSuccess()
			} catch (t: Throwable) {
				make(binding.root, getString(string.error_failed_to_import))
					.setSlideAnimation()
					.showAsError()
			}
		}
	}

	private fun defineFileCreator() {
		fileCreator =
			object : FileCreator(this) {
				override fun onCreateFile(uri: Uri) {
					val result = XmlLayoutGenerator().generate(binding.editorLayout, true)

					if (FileUtil.saveFile(this@EditorActivity, uri, result)) {
						make(
							binding.root,
							getString(string.success_saved),
						).setSlideAnimation()
							.showAsSuccess()
					} else {
						make(binding.root, getString(string.error_failed_to_save))
							.setSlideAnimation()
							.showAsError()
						FileUtil.deleteFile(FileUtil.convertUriToFilePath(this@EditorActivity, uri))
					}
				}
			}
	}

	private fun setupDrawerLayout() {
		drawerLayout = binding.drawer
		actionBarDrawerToggle =
			ActionBarDrawerToggle(
				this,
				drawerLayout,
				binding.topAppBar,
				string.palette,
				string.palette,
			)

		(drawerLayout as CustomDrawerLayout).addDrawerListener(actionBarDrawerToggle!!)
		actionBarDrawerToggle!!.syncState()
		(drawerLayout as CustomDrawerLayout).addDrawerListener(
			object : DrawerLayout.SimpleDrawerListener() {
				override fun onDrawerStateChanged(state: Int) {
					super.onDrawerStateChanged(state)
					undoRedo!!.updateButtons()
				}

				override fun onDrawerSlide(
					v: View,
					slideOffset: Float,
				) {
					super.onDrawerSlide(v, slideOffset)
					undoRedo!!.updateButtons()
				}

				override fun onDrawerClosed(v: View) {
					super.onDrawerClosed(v)
					undoRedo!!.updateButtons()
				}

				override fun onDrawerOpened(v: View) {
					super.onDrawerOpened(v)
					undoRedo!!.updateButtons()
				}
			},
		)
	}

	private fun setupStructureView() {
		binding.editorLayout.setStructureView(binding.structureView)

		binding.structureView.apply {
			onItemClickListener = {
				binding.editorLayout.showDefinedAttributes(it)
				drawerLayout.closeDrawer(GravityCompat.END)
			}
		}
	}

	@SuppressLint("SetTextI18n")
	private fun setupDrawerNavigationRail() {
		val paletteMenu = binding.paletteNavigation.menu
		paletteMenu
			.add(Menu.NONE, 0, Menu.NONE, Constants.TAB_TITLE_COMMON)
			.setIcon(R.drawable.android)
		paletteMenu
			.add(Menu.NONE, 1, Menu.NONE, Constants.TAB_TITLE_TEXT)
			.setIcon(R.mipmap.ic_palette_text_view)
		paletteMenu
			.add(Menu.NONE, 2, Menu.NONE, Constants.TAB_TITLE_BUTTONS)
			.setIcon(R.mipmap.ic_palette_button)
		paletteMenu
			.add(Menu.NONE, 3, Menu.NONE, Constants.TAB_TITLE_WIDGETS)
			.setIcon(R.mipmap.ic_palette_view)
		paletteMenu
			.add(Menu.NONE, 4, Menu.NONE, Constants.TAB_TITLE_LAYOUTS)
			.setIcon(R.mipmap.ic_palette_relative_layout)
		paletteMenu
			.add(Menu.NONE, 5, Menu.NONE, Constants.TAB_TITLE_CONTAINERS)
			.setIcon(R.mipmap.ic_palette_view_pager)

		binding.listView.layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)

		val adapter = PaletteListAdapter(binding.drawer)
		try {
			adapter.submitPaletteList(projectManager.getPalette(0))

			binding.paletteNavigation.setOnItemSelectedListener { item: MenuItem ->
				try {
					adapter.submitPaletteList(projectManager.getPalette(item.itemId))
					binding.paletteText.text = getString(string.label_palette)
					binding.title.text = item.title
					replaceListViewAdapter(adapter)
				} catch (e: Exception) {
					Toast
						.makeText(
							this,
							"${getString(string.error_failed_to_load_palette)}: ${e.message}",
							Toast.LENGTH_SHORT,
						).show()
				}
				true
			}
			replaceListViewAdapter(adapter)
		} catch (e: Exception) {
			Toast
				.makeText(
					this,
					"${getString(string.error_failed_to_initialize_palette)}: ${e.message}",
					Toast.LENGTH_SHORT,
				).show()
		}
		clear()
	}

	private fun replaceListViewAdapter(adapter: RecyclerView.Adapter<*>) {
		binding.listView.adapter = adapter
	}

	private fun isProjectReady(): Boolean {
		if (!::project.isInitialized) {
			ToastUtils.showShort(getString(R.string.loading_project))
			return false
		}
		return true
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		val id = item.itemId
		undoRedo!!.updateButtons()
		if (actionBarDrawerToggle!!.onOptionsItemSelected(item)) return true

		when (id) {
			R.id.resources_manager,
			R.id.preview,
			R.id.export_xml,
			R.id.export_as_image,
			R.id.save_xml,
			R.id.exit_editor,
			R.id.edit_xml -> {
				if (!isProjectReady()) return false
			}
		}

		when (id) {
			android.R.id.home -> {
				drawerLayout.openDrawer(GravityCompat.START)
				return true
			}

			R.id.undo -> {
				binding.editorLayout.undo()
				return true
			}

			R.id.redo -> {
				binding.editorLayout.redo()
				return true
			}

			R.id.show_structure -> {
				drawerLayout.openDrawer(GravityCompat.END)
				return true
			}

			R.id.edit_xml -> {
				showXml()
				return true
			}

			R.id.resources_manager -> {
				startActivity(
					Intent(this, ResourceManagerActivity::class.java)
						.putExtra(Constants.EXTRA_KEY_PROJECT, project),
				)
				return true
			}

			R.id.preview -> {
				val result = XmlLayoutGenerator().generate(binding.editorLayout, true)
				if (result.isEmpty()) {
					showNothingDialog()
				} else {
					lifecycleScope.launch {
						if (!saveXml()) return@launch
						startActivity(
							Intent(this@EditorActivity, PreviewLayoutActivity::class.java)
								.putExtra(Constants.EXTRA_KEY_LAYOUT, project.currentLayout),
						)
					}
				}
				return true
			}

			R.id.export_xml -> {
				exportLayout()

				return true
			}

			R.id.export_as_image -> {
				if (binding.editorLayout.getChildAt(0) != null) {
					showSaveMessage(
						Utils.saveBitmapAsImageToGallery(
							this,
							createBitmapFromView(binding.editorLayout),
							project.name,
						),
					)
				} else {
					make(binding.root, getString(string.info_add_some_views))
						.setFadeAnimation()
						.setType(SBUtils.Type.INFO)
						.show()
				}
				return true
			}

			R.id.save_xml -> {
				MaterialAlertDialogBuilder(this@EditorActivity)
					.setTitle(string.save)
					.setMessage(string.save_layout_message)
					.setCancelable(false)
					.setNeutralButton(string.cancel) { d, _ ->
						d.cancel()
					}.setNegativeButton(string.export_as_image) { d, _ ->
						if (binding.editorLayout.getChildAt(0) != null) {
							showSaveMessage(
								Utils.saveBitmapAsImageToGallery(
									this,
									createBitmapFromView(binding.editorLayout),
									project.name,
								),
							)
						} else {
							make(binding.root, getString(string.info_add_some_views))
								.setFadeAnimation()
								.setType(SBUtils.Type.INFO)
								.show()
						}
					}.setPositiveButton(string.export_layout) { _, _ ->
						exportLayout()
					}.show()
				return true
			}

			R.id.exit_editor -> {
				if (binding.editorLayout.isLayoutModified()) {
					showSaveChangesDialog()
				} else {
					finishAfterTransition()
				}
				return true
			}

			else -> return false
		}
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		val isReady = ::project.isInitialized
		menu.findItem(R.id.resources_manager)?.isEnabled = isReady
		menu.findItem(R.id.preview)?.isEnabled = isReady
		menu.findItem(R.id.export_xml)?.isEnabled = isReady
		menu.findItem(R.id.export_as_image)?.isEnabled = isReady
		menu.findItem(R.id.save_xml)?.isEnabled = isReady
		menu.findItem(R.id.edit_xml)?.isEnabled = isReady
		menu.findItem(R.id.exit_editor)?.isEnabled = isReady
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onConfigurationChanged(config: Configuration) {
		super.onConfigurationChanged(config)
		actionBarDrawerToggle!!.onConfigurationChanged(config)
		undoRedo!!.updateButtons()
	}

	override fun onPostCreate(savedInstanceState: Bundle?) {
		super.onPostCreate(savedInstanceState)
		actionBarDrawerToggle!!.syncState()
		if (undoRedo != null) undoRedo!!.updateButtons()
	}

	override fun onResume() {
		super.onResume()
        if (::project.isInitialized) {
            DrawableManager.loadFromFiles(project.drawables)
        }
		if (undoRedo != null) undoRedo!!.updateButtons()
	}

	override fun onDestroy() {
		super.onDestroy()
		buildProgress?.dismiss()
		projectManager.closeProject()
		if (isFinishing) ProjectViews.clear()
	}

	private fun showXml() {
		val result = XmlLayoutGenerator().generate(binding.editorLayout, true)
		if (result.isEmpty()) {
			showNothingDialog()
		} else {
			lifecycleScope.launch {
				saveXml()
				finish()
			}
		}
	}

	private fun showNothingDialog() {
		MaterialAlertDialogBuilder(this)
			.setTitle(string.nothing)
			.setMessage(string.msg_add_some_widgets)
			.setPositiveButton(string.okay) { d, _ -> d.cancel() }
			.show()
	}

	@SuppressLint("RestrictedApi")
	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		if (menu is MenuBuilder) menu.setOptionalIconsVisible(true)

		menuInflater.inflate(R.menu.menu_editor, menu)
		val undo = menu.findItem(R.id.undo)
		val redo = menu.findItem(R.id.redo)
		undoRedo = UndoRedoManager(undo, redo)
		binding.editorLayout.bindUndoRedoManager(undoRedo)
		val wasModified = binding.editorLayout.isLayoutModified()
		binding.editorLayout.updateUndoRedoHistory()
		if (!wasModified) binding.editorLayout.markAsSaved()
		updateUndoRedoBtnState()
		return super.onCreateOptionsMenu(menu)
	}

	private fun updateUndoRedoBtnState() {
		Handler(Looper.getMainLooper()).postDelayed(updateMenuIconsState, 10)
	}

	private fun showSaveMessage(success: Boolean) {
		if (success) {
			make(binding.root, getString(string.success_saved_to_gallery))
				.setFadeAnimation()
				.setType(SBUtils.Type.INFO)
				.show()
		} else {
			make(binding.root, getString(string.error_failed_to_save_gallery))
				.setFadeAnimation()
				.setType(SBUtils.Type.ERROR)
				.show()
		}
	}

	private fun setToolbarButtonOnClickListener(binding: ActivityLayoutEditorBinding) {
		TooltipCompat.setTooltipText(binding.viewType, getString(string.tooltip_view_type))
		TooltipCompat.setTooltipText(binding.deviceSize, getString(string.tooltip_size))
		binding.viewType.setOnClickListener { view ->
			val popupMenu = PopupMenu(view.context, view)
			popupMenu.inflate(R.menu.menu_view_type)
			popupMenu.setOnMenuItemClickListener {
				val id = it.itemId
				when (id) {
					R.id.view_type_design -> {
						binding.editorLayout.viewType = DesignEditor.ViewType.DESIGN
					}

					R.id.view_type_blueprint -> {
						binding.editorLayout.viewType = DesignEditor.ViewType.BLUEPRINT
					}
				}
				true
			}
			popupMenu.show()
		}
		binding.deviceSize.setOnClickListener {
			val popupMenu = PopupMenu(it.context, it)
			popupMenu.inflate(R.menu.menu_device_size)
			popupMenu.setOnMenuItemClickListener { item ->
				val id = item.itemId
				when (id) {
					R.id.device_size_small -> {
						binding.editorLayout.resizeLayout(DeviceConfiguration(DeviceSize.SMALL))
					}

					R.id.device_size_medium -> {
						binding.editorLayout.resizeLayout(DeviceConfiguration(DeviceSize.MEDIUM))
					}

					R.id.device_size_large -> {
						binding.editorLayout.resizeLayout(DeviceConfiguration(DeviceSize.LARGE))
					}
				}
				true
			}
			popupMenu.show()
		}
	}

  private suspend fun openLayout(layoutFile: LayoutFile) {
    val (production, design, layoutName) = withContext(Dispatchers.IO) {
      ProjectViews.prepare(this@EditorActivity, File(layoutFile.path))
      val production = layoutFile.readLayoutFile()
      var design = layoutFile.readDesignFile()

      if (design.isNullOrBlank() && !production.isNullOrBlank()) {
        val converted = withContext(Dispatchers.Default) {
					ConvertImportedXml(production).getXmlConverted(this@EditorActivity)
				}
        if (!converted.isNullOrBlank()) {
          layoutFile.saveDesignFile(converted)
          design = converted
        }
      }
      Triple(production, design, layoutFile.name)
    }
    originalProductionXml = production
    originalDesignXml = design

      currentLayoutBasePath = File(layoutFile.path).parent
      binding.editorLayout.loadLayoutFromParser(design, currentLayoutBasePath, layoutName.removeSuffix(".xml"))

		openedLayout = layoutFile
		project.currentLayout = layoutFile
		supportActionBar?.subtitle = layoutName

		if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
			drawerLayout.closeDrawer(GravityCompat.START)
		}

		binding.editorLayout.post {
			binding.editorLayout.requestLayout()
			binding.editorLayout.invalidate()
			binding.editorLayout.updateUndoRedoHistory()
			binding.editorLayout.markAsSaved()
		}

		val build = withContext(Dispatchers.IO) { PreviewBuild.of(File(layoutFile.path)) }
		val message =
			if (build == null && binding.editorLayout.hasUnavailableViews()) {
				string.layout_editor_build_for_custom_views
			} else {
				string.success_loaded
			}
		make(binding.root, getString(message))
			.setFadeAnimation()
			.setType(SBUtils.Type.INFO)
			.show()
		if (build != null) lifecycleScope.launch { updateCustomViews(layoutFile, build) }
	}

	/** Offers to build the project's views if they are not up to date, and refreshes their attributes. */
	private suspend fun updateCustomViews(layoutFile: LayoutFile, build: PreviewBuild) {
		// Started before this activity was created again. It loads the views when it ends.
		if (previewBuilds.running.value != null) return
		val classNames = binding.editorLayout.customViews().map { it.className }.distinct()
		if (classNames.isEmpty()) return

		val file = File(layoutFile.path)
		val isOutdated = withContext(Dispatchers.IO) { classNames.any(ProjectViews::isOutdated) }
		if (isOutdated) {
			if (!isFinishing) askToBuild(file, build)
		} else if (ProjectViews.hasOldAttributes(file)) {
			// Runs what saving a layout in the IDE runs.
			val linked = build.linkResources() as? PreviewBuild.Result.Success ?: return
			val doesNotFit = withContext(Dispatchers.IO) {
				ProjectViews.prepare(this@EditorActivity, file, linked)
				classNames.any(ProjectViews::isOutdated)
			}
			if (isFinishing || openedLayout?.path != layoutFile.path) return
			if (doesNotFit) {
				askToBuild(file, build)
			} else if (!binding.editorLayout.isLayoutModified()) {
				binding.editorLayout.reload()
			}
		}
	}

	private fun askToBuild(layoutFile: File, build: PreviewBuild) {
		MaterialAlertDialogBuilder(this)
			.setTitle(string.layout_editor_build_title)
			.setMessage(string.layout_editor_build_message)
			.setPositiveButton(string.yes) { _, _ -> previewBuilds.start(layoutFile, build) }
			.setNegativeButton(string.no, null)
			.show()
	}

	private fun observeBuild() {
		lifecycleScope.launch {
			previewBuilds.running.collect { build ->
				buildProgress?.dismiss()
				buildProgress = if (build == null) null else showBuildProgress()
			}
		}
		lifecycleScope.launch {
			previewBuilds.finished.filterNotNull().collect { build ->
				previewBuilds.consumeFinished()
				onBuildFinished(build)
			}
		}
	}

	private fun showBuildProgress(): Dialog =
		MaterialAlertDialogBuilder(this)
			.setTitle(string.layout_editor_building)
			.setView(R.layout.dialog_layout_editor_build)
			.setNegativeButton(string.cancel) { _, _ -> previewBuilds.cancel() }
			.setCancelable(false)
			.show()

	private fun onBuildFinished(build: PreviewBuildModel.Finished) {
		if (!build.isSuccessful) {
			// The views stay as they are: the default, or the last build.
			flashError(getString(string.layout_editor_build_failed))
		} else if (openedLayout?.path == build.layoutFile.path) {
			binding.editorLayout.reload()
			if (binding.editorLayout.hasUnavailableViews()) flashInfo(getString(string.layout_editor_views_not_created))
		}
	}

	/** Not `project.currentLayout`, which is a preference that another editor may have changed since. */
	private fun currentLayoutFileOrNull(): LayoutFile? = openedLayout

	/** Puts the files back as they were opened, in case the preview has saved them since. */
	private suspend fun restoreOriginalXml(layoutFile: LayoutFile) =
		withContext(Dispatchers.IO) {
			originalProductionXml?.let(layoutFile::saveLayout)
			originalDesignXml?.let(layoutFile::saveDesignFile)
		}

	/**
	 * Writes the current editor state to disk.
	 * - Generates XML on the current thread (UI-safe)
	 * - Performs file I/O on Dispatchers.IO
	 * - No UI side-effects (no toast / no markAsSaved) to keep it reusable
	 */
	private suspend fun persistEditorLayout(layoutFile: LayoutFile): Boolean {
		return runCatching {
			if (binding.editorLayout.isEmpty()) {
				return@runCatching withContext(Dispatchers.IO) {
					layoutFile.saveLayout("") && layoutFile.saveDesignFile("")
				}
			}

			val generator = XmlLayoutGenerator()
			val productionXml = generator.generate(binding.editorLayout, true)
			val designXml = generator.generate(binding.editorLayout, false)

			withContext(Dispatchers.IO) {
				layoutFile.saveLayout(productionXml) && layoutFile.saveDesignFile(designXml)
			}
		}.getOrDefault(false)
	}

	/** Writes both files even if nothing changed. */
	private fun exportLayout() {
		val layoutFile = currentLayoutFileOrNull() ?: return
		lifecycleScope.launch {
			if (persistEditorLayout(layoutFile)) {
				binding.editorLayout.markAsSaved()
				make(binding.root, getString(string.success_saved))
					.setSlideAnimation()
					.showAsSuccess()
			} else {
				make(binding.root, getString(string.error_failed_to_save))
					.setSlideAnimation()
					.showAsError()
			}
		}
	}

	/**
	 * Saves the layout if it was changed, because saving formats the file again and drops its comments.
	 * Returns `false` if it could not be written.
	 */
	private suspend fun saveXml(): Boolean {
		if (!binding.editorLayout.isLayoutModified()) return true
		val layoutFile = currentLayoutFileOrNull() ?: return true

		val success = persistEditorLayout(layoutFile)
		if (!success) {
			withContext(Dispatchers.Main) {
				ToastUtils.showShort(getString(string.failed_to_save_layout))
			}
			return false
		}

		binding.editorLayout.markAsSaved()
		ToastUtils.showShort(getString(string.layout_saved))
		return true
	}

	private fun showSaveChangesDialog() {
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.save_changes)
			.setMessage(R.string.msg_save_changes_to_layout)
			.setPositiveButton(R.string.save_changes_and_exit) { _, _ ->
				lifecycleScope.launch {
					if (saveXml()) finishAfterTransition()
				}
			}.setNegativeButton(R.string.discard_changes_and_exit) { _, _ ->
				lifecycleScope.launch {
					val layoutFile = currentLayoutFileOrNull() ?: run {
						finishAfterTransition()
						return@launch
					}
					restoreOriginalXml(layoutFile)
					finishAfterTransition()
				}
			}.setNeutralButton(R.string.cancel_and_stay_in_editor) { dialog, _ ->
				dialog.dismiss()
			}.setCancelable(false)
			.show()
	}

}
