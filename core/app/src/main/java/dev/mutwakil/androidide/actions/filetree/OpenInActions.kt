package dev.mutwakil.androidide.actions.filetree

import android.content.Context
import android.content.Intent
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.requireFile
import dev.mutwakil.androidide.activities.TerminalActivity
import dev.mutwakil.androidide.resources.R

/** Opens the terminal in the directory, or in that of the file, that the menu is for. */
class OpenInTerminalAction(
	context: Context,
	override val order: Int,
) : BaseFileTreeAction(context, R.string.file_tree_open_in_terminal, R.drawable.ic_terminal) {
	override val id = "ide.editor.fileTree.openInTerminal"

	override suspend fun execAction(data: ActionData) {
		val file = data.requireFile()
		val directory = if (file.isDirectory) file else file.parentFile!!
		val activity = data.requireActivity()
		activity.startActivity(
			Intent(activity, TerminalActivity::class.java)
				.putExtra(TERMUX_ACTIVITY.EXTRA_SESSION_WORKING_DIR, directory.path)
				.putExtra(TERMUX_ACTIVITY.EXTRA_SESSION_NAME, directory.name),
		)
	}
}

/** Looks for a text in the files of a directory only. */
class FindInDirectoryAction(
	context: Context,
	override val order: Int,
) : BaseDirNodeAction(context, R.string.file_tree_find_in_files, R.drawable.ic_search_project) {
	override val id = "ide.editor.fileTree.findInFiles"

	override suspend fun execAction(data: ActionData) {
		data.requireActivity().findInDirectory(data.requireFile())
	}
}

/** For files that were changed outside the IDE. */
class ReloadAction(
	context: Context,
	override val order: Int,
) : BaseDirNodeAction(context, R.string.file_tree_reload, R.drawable.ic_refresh) {
	override val id = "ide.editor.fileTree.reload"

	override suspend fun execAction(data: ActionData) = requestFileListing()
}
