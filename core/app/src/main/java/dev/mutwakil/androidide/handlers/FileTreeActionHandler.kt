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

package dev.mutwakil.androidide.handlers

import android.content.Context
import android.net.Uri
import androidx.core.view.GravityCompat
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.ActionItem.Location.EDITOR_FILE_TREE
import dev.mutwakil.androidide.actions.ActionMenu
import dev.mutwakil.androidide.actions.ActionsRegistry
import dev.mutwakil.androidide.actions.internal.DefaultActionsRegistry
import dev.mutwakil.androidide.activities.ExternalFileInstallActivity
import dev.mutwakil.androidide.activities.editor.EditorHandlerActivity
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.eventbus.events.filetree.FileClickEvent
import dev.mutwakil.androidide.eventbus.events.filetree.FileLongClickEvent
import dev.mutwakil.androidide.events.FileContextMenuItemClickEvent
import dev.mutwakil.androidide.filetree.FileTreeNode
import dev.mutwakil.androidide.fragments.sheets.OptionsListFragment
import dev.mutwakil.androidide.models.SheetOption
import dev.mutwakil.androidide.plugins.extensions.FileTabMenuItem
import dev.mutwakil.androidide.templates.impl.zip.AitFormat
import dev.mutwakil.androidide.utils.PLUGIN_ARCHIVE_EXTENSION
import dev.mutwakil.androidide.utils.flashError
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode.MAIN
import java.io.File

/**
 * Handles events related to files in filetree.
 *
 * @author Akash Yadav
 */
@Suppress("unused")
class FileTreeActionHandler : BaseEventHandler() {
	companion object {
		const val TAG_FILE_OPTIONS_FRAGMENT = "file_options_fragment"
		const val MB_10: Long = 10 * 1024 * 1024
		private val INSTALLABLE_EXTENSIONS = setOf(PLUGIN_ARCHIVE_EXTENSION, AitFormat.EXTENSION)
	}

	@Subscribe(threadMode = MAIN)
	fun onFileClicked(event: FileClickEvent) {
		if (!checkIsEditorActivity(event)) {
			logCannotHandle(event)
			return
		}

		if (event.file.isDirectory) {
			return
		}

		val context = event[Context::class.java]!! as EditorHandlerActivity
		context.binding.root.closeDrawer(GravityCompat.START)
		if (event.file.name.endsWith(".apk")) {
			context.apkInstallationViewModel.installApk(
				context = context,
				apk = event.file,
				launchInDebugMode = false,
			)
			return
		}

		if (event.file.extension.lowercase() in INSTALLABLE_EXTENSIONS) {
			context.startActivity(ExternalFileInstallActivity.intent(context, Uri.fromFile(event.file)))
			return
		}

		if (MB_10 < event.file.length()) {
			flashError("File is too big!")
			log.warn("Cannot open {} as it is too big. File size: {} bytes", event.file, event.file.length())
			return
		}

		context.openFile(event.file)
	}

	@Subscribe(threadMode = MAIN)
	fun onFileLongClicked(event: FileLongClickEvent) {
		if (!checkIsEditorActivity(event)) {
			logCannotHandle(event)
			return
		}

		val context = event[Context::class.java]!! as EditorHandlerActivity
		createFileOptionsFragment(context, event.file, event[FileTreeNode::class.java])
			.show(context.supportFragmentManager, TAG_FILE_OPTIONS_FRAGMENT)
	}

	private fun createFileOptionsFragment(
		context: EditorHandlerActivity,
		file: File,
		node: FileTreeNode?,
	): OptionsListFragment {
		val data = ActionData()
		data.apply {
			put(Context::class.java, context)
			put(File::class.java, file)
			if (node != null) put(FileTreeNode::class.java, node)
		}

		val fragment = optionsFor(ActionsRegistry.getInstance().getActions(EDITOR_FILE_TREE).values, data)

		IDEApplication
			.getPluginManager()
			?.getFileTabMenuItems(file)
			?.filter { it.isEnabled && it.isVisible }
			?.forEach { item ->
				fragment.addOption(
					SheetOption("plugin.file.${item.id}", null, item.title, file).apply { this.extra = item },
				)
			}

		return fragment
	}

	private fun optionsFor(
		actions: Collection<ActionItem>,
		data: ActionData,
	): OptionsListFragment {
		val fragment = OptionsListFragment()
		for (action in actions) {
			action.prepare(data)
			if (!action.enabled || !action.visible) continue
			val label = if (action is ActionMenu) "${action.label}…" else action.label
			fragment.addOption(SheetOption(action.id, action.icon, label, FileTreeOption(action, data)))
		}
		return fragment
	}

	/** The actions of a menu are only known to it, and not to the registry. */
	private class FileTreeOption(
		val action: ActionItem,
		val data: ActionData,
	)

	@Subscribe(threadMode = MAIN)
	internal fun onFileOptionClicked(event: FileContextMenuItemClickEvent) {
		val option = event.option
		val extra = option.extra
		if (extra is FileTabMenuItem) {
			runCatching { extra.action() }.onFailure { log.error("Plugin file menu action failed", it) }
			return
		}
		if (extra !is FileTreeOption) return
		val (action, data) = extra.action to extra.data
		if (action is ActionMenu) {
			val context = data[Context::class.java] as EditorHandlerActivity
			optionsFor(action.children, data).show(context.supportFragmentManager, TAG_FILE_OPTIONS_FRAGMENT)
			return
		}
		(ActionsRegistry.getInstance() as DefaultActionsRegistry).executeAction(action, data)
	}
}
