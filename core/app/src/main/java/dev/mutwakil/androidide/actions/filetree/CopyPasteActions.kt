package dev.mutwakil.androidide.actions.filetree

import android.content.Context
import androidx.activity.viewModels
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.markInvisible
import dev.mutwakil.androidide.actions.requireFile
import dev.mutwakil.androidide.activities.editor.EditorHandlerActivity
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.viewmodel.FileManagerViewModel
import java.io.File

/** What [CutFileAction] and [CopyFileAction] took, for [PasteFileAction]. */
internal object FileClipboard {
	var file: File? = null
		private set
	var isCut = false
		private set

	fun set(
		file: File,
		isCut: Boolean,
	) {
		this.file = file
		this.isCut = isCut
	}

	fun clear() {
		file = null
	}
}

private fun File.isProject() = path == IProjectManager.getInstance().projectDirPath

class CutFileAction(
	context: Context,
	override val order: Int,
) : BaseFileTreeAction(context, R.string.file_tree_cut, R.drawable.ic_cut) {
	override val id = "ide.editor.fileTree.cut"

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (visible && data.requireFile().isProject()) markInvisible()
		hideForPart(data)
	}

	override suspend fun execAction(data: ActionData) = FileClipboard.set(data.requireFile(), isCut = true)
}

class CopyFileAction(
	context: Context,
	override val order: Int,
) : BaseFileTreeAction(context, R.string.copy, R.drawable.ic_copy) {
	override val id = "ide.editor.fileTree.copy"

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (visible && data.requireFile().isProject()) markInvisible()
		hideForPart(data)
	}

	override suspend fun execAction(data: ActionData) = FileClipboard.set(data.requireFile(), isCut = false)
}

/** Puts a file or a directory into the directory, or beside the file, that the menu is for. */
class PasteFileAction(
	context: Context,
	override val order: Int,
) : BaseFileTreeAction(context, R.string.file_tree_paste, R.drawable.ic_paste) {
	override val id = "ide.editor.fileTree.paste"

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (FileClipboard.file?.exists() != true) markInvisible()
	}

	override suspend fun execAction(data: ActionData) {
		val source = FileClipboard.file ?: return
		val file = data.requireFile()
		val isCut = FileClipboard.isCut
		data.requireActivity().transfer(source, if (file.isDirectory) file else file.parentFile!!, isCut) {
			if (isCut) FileClipboard.clear()
			revealInFileTree(it)
		}
	}
}

/** Copies a file or a directory to the place where it is, under another name. */
class DuplicateAction(
	context: Context,
	override val order: Int,
) : BaseFileTreeAction(context, R.string.file_tree_duplicate, R.drawable.ic_duplicate) {
	override val id = "ide.editor.fileTree.duplicate"

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (visible && data.requireFile().isProject()) markInvisible()
		hideForPart(data)
	}

	override suspend fun execAction(data: ActionData) {
		val file = data.requireFile()
		data.requireActivity().transfer(file, file.parentFile!!, isMoved = false, ::revealInFileTree)
	}
}

/** What is copied or moved is the file on the disk, so what is typed in the editors is saved before. */
private suspend fun EditorHandlerActivity.transfer(
	source: File,
	directory: File,
	isMoved: Boolean,
	onDone: (File) -> Unit,
) {
	saveAll(notify = false, requestSync = false)
	val files: FileManagerViewModel by viewModels()
	files.transfer(source, directory, isMoved, editorViewModel.getOpenedFiles(), this, onDone)
}
