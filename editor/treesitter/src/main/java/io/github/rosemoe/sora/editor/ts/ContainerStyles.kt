package io.github.rosemoe.sora.editor.ts

/**
 * The styles of the containers around a place in a line, for the text that no other capture covers:
 * the quotes of a string whose templates have a color of their own, for example.
 *
 * Columns only go up from one call to the next.
 */
internal class ContainerStyles(
	private val normalStyle: Long,
) {
	private class Container(
		val end: Int,
		val style: Long,
	)

	private val containers = ArrayDeque<Container>()

	/** Enters a container that goes on until the column [end]. It is in those already entered. */
	fun enter(
		end: Int,
		style: Long,
	) {
		containers.addLast(Container(end, style))
	}

	/** Calls [action] with the start and the style of each part of the text from [start] to [end]. */
	fun forEachPart(
		start: Int,
		end: Int,
		action: (column: Int, style: Long) -> Unit,
	) {
		var column = start
		while (column < end) {
			while (containers.isNotEmpty() && containers.last().end <= column) containers.removeLast()
			val container = containers.lastOrNull()
			action(column, container?.style ?: normalStyle)
			column = minOf(end, container?.end ?: end)
		}
	}
}
