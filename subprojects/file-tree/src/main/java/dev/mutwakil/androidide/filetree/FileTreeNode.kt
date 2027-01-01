package dev.mutwakil.androidide.filetree

import androidx.annotation.DrawableRes
import java.io.File

/** A file, a directory or a group of them in a [FileTree]. Two nodes are equal if their rows look the same. */
data class FileTreeNode(
	/** Tells the node from all others, and stays the same when the tree is read again. */
	val id: String,
	val name: String,
	@DrawableRes val icon: Int,
	/** What the actions on the node work with, or null for a group that is no directory of its own. */
	val file: File?,
	/** Text behind the name, such as the source set or the module. */
	val note: String? = null,
	val isBold: Boolean = false,
	/** The files and directories that this node or the nodes below it show. */
	internal val covers: List<File> = listOfNotNull(file),
	val isExpandable: Boolean = false,
) {
	/** Reads the nodes below this one. It is not part of what makes nodes equal. */
	internal var children: () -> List<FileTreeNode> = ::emptyList
		private set

	internal fun with(children: () -> List<FileTreeNode>): FileTreeNode = copy(isExpandable = true).also { it.children = children }
}

/** A line of a [FileTree]. */
data class FileTreeRow(
	val node: FileTreeNode,
	val depth: Int,
	val isExpanded: Boolean,
)

/** How a [FileTree] arranges the files, as in the Project tool window of Android Studio. */
enum class FileTreeView {
	/** By modules, and then by what the files are for. */
	ANDROID,

	/** As they are on the disk. */
	PROJECT,
}
