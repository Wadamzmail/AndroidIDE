package dev.mutwakil.androidide.actions.filetree

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.blankj.utilcode.util.ClipboardUtils
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.ActionMenu
import dev.mutwakil.androidide.actions.requireFile
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.flashSuccess
import java.io.File

/** The ways to name a file, as Android Studio offers them. */
class CopyPathAction(
	context: Context,
	override val order: Int,
) : ActionMenu {
	override val id = "ide.editor.fileTree.copyPath"
	override var label = context.getString(R.string.copy_path)
	override var visible = true
	override var enabled = true
	override var icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_copy_path)
	override var requiresUIThread = true
	override var location = ActionItem.Location.EDITOR_FILE_TREE

	override val children: MutableSet<ActionItem> =
		linkedSetOf(
			CopyAs(context, "absolute", R.string.file_tree_absolute_path) { it.absolutePath },
			CopyAs(context, "relative", R.string.file_tree_path_from_project) { relativePath(it, File(IProjectManager.getInstance().projectDirPath)) },
			CopyAs(context, "name", R.string.file_name) { it.name },
		)

	private class CopyAs(
		context: Context,
		id: String,
		@StringRes label: Int,
		private val text: (File) -> String,
	) : BaseFileTreeAction(context, label) {
		override val id = "ide.editor.fileTree.copyPath.$id"

		override suspend fun execAction(data: ActionData) {
			ClipboardUtils.copyText("[AndroidIDE] Copied File Path", text(data.requireFile()))
			flashSuccess(R.string.copied)
		}
	}
}

/** The path from [project], or the whole path for what is not in it. */
internal fun relativePath(
	file: File,
	project: File,
): String = if (file.startsWith(project)) file.relativeTo(project).invariantSeparatorsPath.ifEmpty { "." } else file.absolutePath
