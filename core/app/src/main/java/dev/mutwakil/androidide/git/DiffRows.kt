package dev.mutwakil.androidide.git

import dev.mutwakil.androidide.git.core.models.DiffLine
import dev.mutwakil.androidide.git.core.models.FileDiff

/** A row of a diff on the screen. */
sealed interface DiffRow {
	/** Stands for lines that are left out. */
	data object Gap : DiffRow

	/** A line of one of the versions, or of both. */
	data class Single(
		val line: DiffLine,
		/** Whether the line was replaced, and not only added or removed. */
		val isModified: Boolean,
	) : DiffRow

	/** What the two versions have next to each other. */
	data class Sides(
		val old: Single?,
		val new: Single?,
	) : DiffRow
}

object DiffRows {
	fun unified(diff: FileDiff): List<DiffRow> =
		rows(diff) { removed, added ->
			val isModified = removed.isNotEmpty() && added.isNotEmpty()
			(removed + added).map { DiffRow.Single(it, isModified) }
		}

	fun sideBySide(diff: FileDiff): List<DiffRow> =
		rows(diff) { removed, added ->
			val isModified = removed.isNotEmpty() && added.isNotEmpty()
			(0 until maxOf(removed.size, added.size)).map { i ->
				DiffRow.Sides(
					removed.getOrNull(i)?.let { DiffRow.Single(it, isModified) },
					added.getOrNull(i)?.let { DiffRow.Single(it, isModified) },
				)
			}
		}.map { if (it is DiffRow.Single) DiffRow.Sides(it, it) else it }

	/** Calls [change] for each run of removed and added lines that follow each other. */
	private fun rows(
		diff: FileDiff,
		change: (removed: List<DiffLine>, added: List<DiffLine>) -> List<DiffRow>,
	): List<DiffRow> =
		buildList {
			diff.hunks.forEachIndexed { index, hunk ->
				if (index > 0) add(DiffRow.Gap)
				val removed = mutableListOf<DiffLine>()
				val added = mutableListOf<DiffLine>()

				fun flush() {
					addAll(change(removed.toList(), added.toList()))
					removed.clear()
					added.clear()
				}

				for (line in hunk.lines) {
					when (line.kind) {
						DiffLine.Kind.CONTEXT -> {
							flush()
							add(DiffRow.Single(line, isModified = false))
						}

						DiffLine.Kind.REMOVED -> {
							if (added.isNotEmpty()) flush()
							removed += line
						}

						DiffLine.Kind.ADDED -> {
							added += line
						}
					}
				}
				flush()
			}
		}

	/** The rows at which the changes start, one for each run of changed lines. */
	fun changeStarts(rows: List<DiffRow>): List<Int> = rows.indices.filter { isChange(rows[it]) && (it == 0 || !isChange(rows[it - 1])) }

	private fun isChange(row: DiffRow): Boolean =
		when (row) {
			DiffRow.Gap -> false
			is DiffRow.Single -> row.line.kind != DiffLine.Kind.CONTEXT
			is DiffRow.Sides -> (row.old ?: row.new)?.line?.kind != DiffLine.Kind.CONTEXT
		}
}
