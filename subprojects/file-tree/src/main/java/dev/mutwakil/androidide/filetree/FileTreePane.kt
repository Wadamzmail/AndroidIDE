package dev.mutwakil.androidide.filetree

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import dev.mutwakil.androidide.filetree.databinding.FileTreePaneBinding
import dev.mutwakil.androidide.resources.R.string

/** The list of a [FileTree] below a bar with the view and the actions for the whole tree. */
class FileTreePane
	@JvmOverloads
	constructor(
		context: Context,
		attrs: AttributeSet? = null,
	) : LinearLayout(context, attrs) {
		private val binding: FileTreePaneBinding
		private var isEmpty = false
		private var isLoading = false

		var onViewChosen: (FileTreeView) -> Unit = {}
		var onLocate: () -> Unit = {}
		var onCollapseAll: () -> Unit = {}

		init {
			orientation = VERTICAL
			setBackgroundColor(context.getColor(R.color.file_tree_background))
			binding = FileTreePaneBinding.inflate(LayoutInflater.from(context), this)
			binding.view.setOnClickListener { chooseView() }
			binding.locate.setOnClickListener { onLocate() }
			binding.collapseAll.setOnClickListener { onCollapseAll() }
			for (button in listOf(binding.locate, binding.collapseAll)) TooltipCompat.setTooltipText(button, button.contentDescription)
		}

		val list: FileTreeList
			get() = binding.list

		fun showView(view: FileTreeView) = binding.viewName.setText(nameOf(view))

		/** Shows [rows], or that they are being read if they are null. */
		fun showRows(
			rows: List<FileTreeRow>?,
			whenShown: () -> Unit = {},
		) {
			isEmpty = rows == null
			showProgress()
			list.show(rows.orEmpty(), whenShown)
		}

		/** Shows what is loading. See [FileTree.loading]. */
		fun showLoading(ids: Set<String>) {
			isLoading = FileTree.WHOLE in ids
			showProgress()
			list.showLoading(ids - FileTree.WHOLE)
		}

		private fun showProgress() {
			binding.progress.isVisible = isEmpty || isLoading
		}

		private fun chooseView() {
			val menu = PopupMenu(context, binding.view)
			for (view in FileTreeView.entries) {
				menu.menu.add(nameOf(view)).setOnMenuItemClickListener {
					onViewChosen(view)
					true
				}
			}
			menu.show()
		}

		private fun nameOf(view: FileTreeView): Int =
			when (view) {
				FileTreeView.ANDROID -> string.file_tree_view_android
				FileTreeView.PROJECT -> string.file_tree_view_project
			}
	}

/** The labels in the language of [context]. */
fun FileTreeLabels(context: Context): FileTreeLabels =
	FileTreeLabels(
		gradleScripts = context.getString(string.file_tree_gradle_scripts),
		project = { context.getString(string.file_tree_project_script, it) },
		module = { context.getString(string.file_tree_module_script, it) },
		projectSettings = context.getString(string.file_tree_project_settings),
		projectProperties = context.getString(string.file_tree_project_properties),
		gradleVersion = context.getString(string.file_tree_gradle_version),
		versionCatalog = context.getString(string.file_tree_version_catalog),
		localProperties = context.getString(string.file_tree_local_properties),
		shrinkerRules = { context.getString(string.file_tree_shrinker_rules, it) },
	)
