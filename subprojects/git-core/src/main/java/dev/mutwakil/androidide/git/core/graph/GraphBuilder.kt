package dev.mutwakil.androidide.git.core.graph

/** A line of a [GraphRow], between lanes, which are counted from the left. */
data class GraphLine(
	val from: Int,
	val to: Int,
	/** Lines of the same branch have the same number. */
	val color: Int,
)

/** What a row of a log draws next to its commit. */
data class GraphRow(
	val lane: Int,
	val color: Int,
	/** The lines from the top edge of the row to its middle. */
	val top: List<GraphLine>,
	/** The lines from the middle of the row to its bottom edge. */
	val bottom: List<GraphLine>,
) {
	val laneCount: Int
		get() = maxOf(lane, top.maxOfOrNull { maxOf(it.from, it.to) } ?: 0, bottom.maxOfOrNull { maxOf(it.from, it.to) } ?: 0) + 1
}

/**
 * Puts commits on lanes, one after the other. A commit must come before its parents.
 */
class GraphBuilder {
	private class Lane(
		val expected: String,
		val color: Int,
	)

	/** The commit that each lane goes down to, or null for a lane that is free. */
	private val lanes = ArrayList<Lane?>()
	private var nextColor = 0

	fun add(
		hash: String,
		parents: List<String>,
	): GraphRow {
		val waiting = lanes.indices.filter { lanes[it]?.expected == hash }
		val lane = waiting.firstOrNull() ?: freeLane()
		val color = lanes.getOrNull(lane)?.color ?: nextColor++

		val top =
			lanes.mapIndexedNotNull { index, it ->
				it?.let { GraphLine(index, if (index in waiting) lane else index, it.color) }
			}

		waiting.forEach { lanes[it] = null }
		val bottom = mutableListOf<GraphLine>()
		lanes.forEachIndexed { index, it -> if (it != null) bottom += GraphLine(index, index, it.color) }

		parents.distinct().forEachIndexed { number, parent ->
			val existing = lanes.indexOfFirst { it?.expected == parent }
			if (number > 0 && existing != -1) {
				bottom += GraphLine(lane, existing, lanes[existing]!!.color)
				return@forEachIndexed
			}
			val target = if (number == 0) lane else freeLane()
			val lineColor = if (number == 0) color else nextColor++
			put(target, Lane(parent, lineColor))
			bottom += GraphLine(lane, target, lineColor)
		}
		while (lanes.isNotEmpty() && lanes.last() == null) lanes.removeAt(lanes.lastIndex)

		return GraphRow(lane, color, top, bottom)
	}

	private fun freeLane(): Int = lanes.indexOfFirst { it == null }.takeIf { it != -1 } ?: lanes.size

	private fun put(
		index: Int,
		lane: Lane,
	) {
		while (lanes.size <= index) lanes.add(null)
		lanes[index] = lane
	}
}
