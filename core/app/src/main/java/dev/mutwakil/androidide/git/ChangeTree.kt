package dev.mutwakil.androidide.git

import dev.mutwakil.androidide.git.core.models.FileChange

/** A row of a tree of changed files. */
data class ChangeRow(
	/** Tells rows apart, also when the tree changes. */
	val key: String,
	val kind: Kind,
	val label: String,
	val depth: Int,
	/** The files at or below the row. */
	val changes: List<FileChange>,
	val isCollapsed: Boolean = false,
) {
	enum class Kind { GROUP, DIRECTORY, FILE }

	val change: FileChange
		get() = changes.single()
}

data class ChangeGroup(
	val id: String,
	val title: String,
	val changes: List<FileChange>,
)

/** Lays changed files out as the rows of a tree, without what is inside of the [collapsed] rows. */
object ChangeTree {
	private class Directory(
		val path: String,
	) {
		val directories = sortedMapOf<String, Directory>(String.CASE_INSENSITIVE_ORDER.thenBy { it })
		val files = mutableListOf<FileChange>()

		fun all(): List<FileChange> = directories.values.flatMap { it.all() } + files
	}

	fun rows(
		groups: List<ChangeGroup>,
		byDirectory: Boolean,
		collapsed: Set<String>,
	): List<ChangeRow> =
		buildList {
			for (group in groups) {
				if (group.changes.isEmpty()) continue
				val isCollapsed = group.id in collapsed
				add(ChangeRow(group.id, ChangeRow.Kind.GROUP, group.title, 0, group.changes, isCollapsed))
				if (isCollapsed) continue
				addAll(filesOf(group.id, group.changes, byDirectory, collapsed, depth = 1))
			}
		}

	/** The keys of all rows that have others in them, also of those that are not shown as the one above is collapsed. */
	fun keysToCollapse(
		groups: List<ChangeGroup>,
		byDirectory: Boolean,
	): Set<String> = rows(groups, byDirectory, emptySet()).filter { it.kind != ChangeRow.Kind.FILE }.mapTo(HashSet()) { it.key }

	/** The rows of files that are in no group. */
	fun filesOf(
		id: String,
		changes: List<FileChange>,
		byDirectory: Boolean,
		collapsed: Set<String>,
		depth: Int = 0,
	): List<ChangeRow> {
		val sorted = changes.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path.substringAfterLast('/') })
		if (!byDirectory) return sorted.map { fileRow(id, it, depth) }

		val root = Directory("")
		for (change in sorted) {
			var directory = root
			for (name in change.path.split('/').dropLast(1)) {
				directory = directory.directories.getOrPut(name) { Directory(if (directory.path.isEmpty()) name else "${directory.path}/$name") }
			}
			directory.files += change
		}
		return buildList { addDirectory(root, id, collapsed, depth) }
	}

	private fun MutableList<ChangeRow>.addDirectory(
		directory: Directory,
		id: String,
		collapsed: Set<String>,
		depth: Int,
	) {
		for ((name, child) in directory.directories) {
			// Directories with nothing but another directory in them share a row
			var last = child
			var label = name
			while (last.files.isEmpty() && last.directories.size == 1) {
				val (nextName, next) = last.directories.entries.first()
				label += "/$nextName"
				last = next
			}
			val key = "$id:${last.path}/"
			val isCollapsed = key in collapsed
			add(ChangeRow(key, ChangeRow.Kind.DIRECTORY, label, depth, last.all(), isCollapsed))
			if (!isCollapsed) addDirectory(last, id, collapsed, depth + 1)
		}
		directory.files.mapTo(this) { fileRow(id, it, depth) }
	}

	private fun fileRow(
		id: String,
		change: FileChange,
		depth: Int,
	) = ChangeRow("$id:${change.path}", ChangeRow.Kind.FILE, change.path.substringAfterLast('/'), depth, listOf(change))
}
