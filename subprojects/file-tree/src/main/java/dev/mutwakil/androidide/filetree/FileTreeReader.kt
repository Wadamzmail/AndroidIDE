package dev.mutwakil.androidide.filetree

import java.io.File

/** Makes the nodes of a [FileTreeView] from the files of a project. */
internal interface FileTreeReader {
	fun roots(): List<FileTreeNode>
}

/** Nodes that show directories and files as they are on the disk. */
internal object DiskNodes {
	/** Files of one name can be at the same place, as in two source sets, so the path tells them apart. */
	fun file(
		file: File,
		note: String? = null,
	) = FileTreeNode(file.path, file.name, FileIcons.of(file.name), file, note)

	fun directory(
		parent: String,
		directory: File,
		note: String? = null,
	): FileTreeNode {
		val id = idOf(parent, directory.name, note)
		val node = FileTreeNode(id, directory.name, ProjectLayout.iconOfDirectory(directory), directory, note)
		return node.with { if (ProjectLayout.isSourceRoot(directory)) packages(id, listOf(directory)) else below(id, directory) }
	}

	fun below(
		parent: String,
		directory: File,
	): List<FileTreeNode> {
		val listing = Listing(directory)
		return listing.directories.map { directory(parent, it) } + listing.files.map { file(it) }
	}

	/**
	 * The packages and files in [directories], which are all for the same package. A package that only has another one
	 * in it is shown together with that one.
	 */
	fun packages(
		parent: String,
		directories: List<File>,
		note: String? = null,
	): List<FileTreeNode> {
		val listing = Listing(directories)
		val packages = listing.directories.groupBy { it.name }.values.map { packageNode(parent, it, note) }
		return packages + listing.files.map { file(it, note) }
	}

	private fun packageNode(
		parent: String,
		directories: List<File>,
		note: String?,
	): FileTreeNode {
		var name = directories.first().name
		var deepest = directories
		val above = mutableListOf<String>()
		// A link can lead back to a directory above it
		for (i in 1..MAX_COMPACTED) {
			val listing = Listing(deepest)
			if (listing.files.isNotEmpty()) break
			val next = listing.directories.groupBy { it.name }.values.singleOrNull() ?: break
			deepest.mapTo(above) { it.path }
			deepest = next
			name += "." + deepest.first().name
		}
		val id = idOf(parent, name, note)
		val places = Places(deepest.map { it.path }, above)
		return FileTreeNode(id, name, R.drawable.file_tree_package, deepest.first(), note, covers = deepest, isWhole = deepest.size == 1, places = places)
			.with { packages(id, deepest) }
	}

	/** No name can have what is before the note. */
	private fun idOf(
		parent: String,
		name: String,
		note: String?,
	) = if (note == null) "$parent/$name" else "$parent/$name\u0000$note"

	private const val MAX_COMPACTED = 32
}

internal class ProjectViewReader(
	private val project: File,
) : FileTreeReader {
	override fun roots(): List<FileTreeNode> {
		val root =
			FileTreeNode("project", project.name, R.drawable.file_tree_module, project, isBold = true)
		return listOf(root.with { DiskNodes.below(root.id, project) })
	}
}
