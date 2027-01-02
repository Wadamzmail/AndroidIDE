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
	val covers: List<File> = listOfNotNull(file),
	/** Whether [file] is all that the node stands for, and not only one of several directories that are shown as one. */
	val isWhole: Boolean = true,
	/** What is open while the node is: its directories, and before them those that are shown together with it. */
	val places: Places = Places(listOf(id)),
	val isExpandable: Boolean = false,
) {
	/** Reads the nodes below this one. It is not part of what makes nodes equal. */
	internal var children: () -> List<FileTreeNode> = ::emptyList
		private set

	internal fun with(children: () -> List<FileTreeNode>): FileTreeNode = copy(isExpandable = true).also { it.children = children }
}

/**
 * Packages are shown together or apart by what is in them, so a file that is added can make other nodes of them. What is
 * open is remembered by directory for these.
 */
data class Places(
	val own: List<String>,
	val above: List<String> = emptyList(),
)

/** A line of a [FileTree]. */
data class FileTreeRow(
	val node: FileTreeNode,
	val depth: Int,
	val isExpanded: Boolean,
)

/**
 * The lines of a [FileTree]. Unlike other lists it is only equal to itself, as whoever gets it from a flow compares it with
 * the one before, and that would go through all rows on the UI thread.
 */
class FileTreeRows(
	private val rows: List<FileTreeRow>,
) : AbstractList<FileTreeRow>() {
	override val size get() = rows.size

	override fun get(index: Int) = rows[index]

	override fun equals(other: Any?) = this === other

	override fun hashCode() = System.identityHashCode(this)

	internal fun hasSameAs(other: FileTreeRows?) = other != null && rows == other.rows
}

/** How a [FileTree] arranges the files, as in the Project tool window of Android Studio. */
enum class FileTreeView {
	/** By modules, and then by what the files are for. */
	ANDROID,

	/** As they are on the disk. */
	PROJECT,
}
