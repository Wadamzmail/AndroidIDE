package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.DiffHunk
import dev.mutwakil.androidide.git.core.models.DiffLine
import dev.mutwakil.androidide.git.core.models.FileDiff
import org.eclipse.jgit.diff.Edit
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator

/** Compares two versions of a file line by line. */
object DiffBuilder {
	/** Shows a file whole, with no lines left out between the changes. */
	const val WHOLE_FILE = Int.MAX_VALUE

	fun build(
		old: ByteArray,
		new: ByteArray,
		context: Int = 3,
		ignoreWhitespace: Boolean = false,
	): FileDiff {
		if (RawText.isBinary(old) || RawText.isBinary(new)) {
			return FileDiff(emptyList(), isBinary = true)
		}
		val a = RawText(old)
		val b = RawText(new)
		val comparator = if (ignoreWhitespace) RawTextComparator.WS_IGNORE_ALL else RawTextComparator.DEFAULT
		val edits = HistogramDiff().diff(comparator, a, b)
		return FileDiff(group(edits, context).map { hunk(it, a, b, context) })
	}

	/** Puts edits together whose context lines would touch or overlap. */
	private fun group(
		edits: List<Edit>,
		context: Int,
	): List<List<Edit>> {
		val groups = mutableListOf<MutableList<Edit>>()
		for (edit in edits) {
			val last = groups.lastOrNull()
			if (last != null && edit.beginB - last.last().endB <= 2L * context) last += edit else groups += mutableListOf(edit)
		}
		return groups
	}

	private fun hunk(
		edits: List<Edit>,
		a: RawText,
		b: RawText,
		context: Int,
	): DiffHunk {
		val lines = mutableListOf<DiffLine>()
		val before = minOf(edits.first().beginA, edits.first().beginB, context)
		var oldLine = edits.first().beginA - before
		var newLine = edits.first().beginB - before

		fun addContext(until: Int) {
			while (newLine < until) {
				lines += DiffLine(DiffLine.Kind.CONTEXT, b.getString(newLine), ++oldLine, ++newLine)
			}
		}

		for (edit in edits) {
			addContext(edit.beginB)
			val removed = (edit.beginA until edit.endA).map(a::getString)
			val added = (edit.beginB until edit.endB).map(b::getString)
			// Lines that were replaced one by one are compared further
			val changes = if (removed.size == added.size) removed.zip(added, ::changedParts) else emptyList()
			removed.forEachIndexed { i, text ->
				lines += DiffLine(DiffLine.Kind.REMOVED, text, ++oldLine, null, changes.getOrNull(i)?.first)
			}
			added.forEachIndexed { i, text ->
				lines += DiffLine(DiffLine.Kind.ADDED, text, null, ++newLine, changes.getOrNull(i)?.second)
			}
		}
		addContext((edits.last().endB.toLong() + context).coerceAtMost(b.size().toLong()).toInt())
		return DiffHunk(lines)
	}

	/** What is left of two lines without their common start and end, or nulls if they have little in common. */
	internal fun changedParts(
		old: String,
		new: String,
	): Pair<IntRange?, IntRange?> {
		val start = old.commonPrefixWith(new).length
		val end = old.drop(start).commonSuffixWith(new.drop(start)).length
		val common = old.substring(0, start).trim().length + old.takeLast(end).trim().length
		if (common == 0) return null to null
		return (start until old.length - end).takeIf { !it.isEmpty() } to
			(start until new.length - end).takeIf { !it.isEmpty() }
	}
}
