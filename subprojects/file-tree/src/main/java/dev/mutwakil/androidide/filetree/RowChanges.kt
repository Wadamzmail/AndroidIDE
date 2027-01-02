package dev.mutwakil.androidide.filetree

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback

/**
 * What makes one list of rows the other. Opening a directory only puts rows in at one place, and so the same rows at the
 * beginning and at the end are left out first. What is between them is compared only if it is small: the time for that
 * grows with the square of what changed, and a directory can have thousands of files.
 */
internal class RowChanges(
	private val old: List<FileTreeRow>,
	private val new: List<FileTreeRow>,
) {
	/** How many rows at the beginning and at the end are for the same nodes. */
	private val before: Int
	private val after: Int

	/** The positions in [new] of rows there that look different now. */
	private val changed = mutableListOf<Int>()
	private val diff: DiffUtil.DiffResult?

	init {
		val most = minOf(old.size, new.size)
		var i = 0
		while (i < most && isSame(i, i)) i++
		before = i
		var j = 0
		while (j < most - before && isSame(old.size - 1 - j, new.size - 1 - j)) j++
		after = j

		for (k in 0 until before) if (old[k] != new[k]) changed += k
		for (k in after downTo 1) if (old[old.size - k] != new[new.size - k]) changed += new.size - k

		val removed = old.size - before - after
		val added = new.size - before - after
		diff = if (removed > 0 && added > 0 && removed + added <= MAX_COMPARED) DiffUtil.calculateDiff(Middle(removed, added), false) else null
	}

	private fun isSame(
		i: Int,
		j: Int,
	) = old[i].node.id == new[j].node.id

	fun tell(callback: ListUpdateCallback) {
		val removed = old.size - before - after
		val added = new.size - before - after
		if (diff != null) {
			diff.dispatchUpdatesTo(Moved(callback))
		} else {
			if (removed > 0) callback.onRemoved(before, removed)
			if (added > 0) callback.onInserted(before, added)
		}
		for (position in changed) callback.onChanged(position, 1, null)
	}

	/** Tells what changed between the rows that stayed by the positions in the whole list. */
	private inner class Moved(
		private val callback: ListUpdateCallback,
	) : ListUpdateCallback {
		override fun onInserted(
			position: Int,
			count: Int,
		) = callback.onInserted(before + position, count)

		override fun onRemoved(
			position: Int,
			count: Int,
		) = callback.onRemoved(before + position, count)

		override fun onMoved(
			from: Int,
			to: Int,
		) = callback.onMoved(before + from, before + to)

		override fun onChanged(
			position: Int,
			count: Int,
			payload: Any?,
		) = callback.onChanged(before + position, count, payload)
	}

	private inner class Middle(
		private val removed: Int,
		private val added: Int,
	) : DiffUtil.Callback() {
		override fun getOldListSize() = removed

		override fun getNewListSize() = added

		override fun areItemsTheSame(
			i: Int,
			j: Int,
		) = isSame(before + i, before + j)

		override fun areContentsTheSame(
			i: Int,
			j: Int,
		) = old[before + i] == new[before + j]
	}

	private companion object {
		const val MAX_COMPARED = 1000
	}
}
