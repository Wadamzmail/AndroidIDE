package dev.mutwakil.androidide.git.core.models

/** The differences between two versions of a file. */
data class FileDiff(
	val hunks: List<DiffHunk>,
	val isBinary: Boolean = false,
) {
	val added: Int
		get() = hunks.sumOf { hunk -> hunk.lines.count { it.kind == DiffLine.Kind.ADDED } }

	val removed: Int
		get() = hunks.sumOf { hunk -> hunk.lines.count { it.kind == DiffLine.Kind.REMOVED } }
}

/** Changed lines that are close to each other, with some of the lines around them. */
data class DiffHunk(
	val lines: List<DiffLine>,
)

data class DiffLine(
	val kind: Kind,
	val text: String,
	/** The number of the line in the old version, from 1, or null if it is not in it. */
	val oldNumber: Int?,
	val newNumber: Int?,
	/** The part of the line that differs from the line it replaces or is replaced by. */
	val changed: IntRange? = null,
) {
	enum class Kind { CONTEXT, ADDED, REMOVED }
}
