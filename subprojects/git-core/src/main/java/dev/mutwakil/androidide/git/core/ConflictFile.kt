package dev.mutwakil.androidide.git.core

/** A file with the markers that git puts around conflicts, taken apart. */
data class ConflictFile(
	val parts: List<Part>,
) {
	sealed interface Part

	/** Lines without conflicts. */
	data class Text(
		val lines: List<String>,
	) : Part

	data class Conflict(
		val ours: List<String>,
		val theirs: List<String>,
		val oursLabel: String,
		val theirsLabel: String,
	) : Part

	val conflicts: List<Conflict>
		get() = parts.filterIsInstance<Conflict>()

	/** The text of the file with the lines of [choices] for its conflicts, in their order. */
	fun resolve(choices: List<List<String>>): String {
		require(choices.size == conflicts.size) { "${conflicts.size} conflicts, but ${choices.size} choices" }
		val chosen = choices.iterator()
		return parts
			.flatMap { part ->
				when (part) {
					is Text -> part.lines
					is Conflict -> chosen.next()
				}
			}.joinToString("\n")
	}

	/** The lines of a conflict, by their number. [base] is where the common version starts, or [separator] without one. */
	data class Place(
		val start: Int,
		val base: Int,
		val separator: Int,
		val end: Int,
	)

	companion object {
		private const val OURS = '<'
		private const val BASE = '|'
		private const val SEPARATOR = '='
		private const val THEIRS = '>'

		/** Git can be told to write longer markers with `conflict-marker-size`. */
		private const val MIN_WIDTH = 7

		private fun String.widthOf(marker: Char) = indexOfFirst { it != marker }.let { if (it == -1) length else it }

		private fun String.isMarker(
			marker: Char,
			width: Int,
		) = widthOf(marker) == width && (length == width || this[width] in " \r")

		private fun String.label(width: Int) = drop(width).trim()

		/** Takes [text] apart. What looks like a conflict but does not end like one is text. */
		fun parse(text: String): ConflictFile {
			val lines = text.split("\n")
			val parts = mutableListOf<Part>()
			var next = 0
			for (place in find(lines)) {
				if (place.start > next) parts += Text(lines.subList(next, place.start).toList())
				val width = lines[place.start].widthOf(OURS)
				parts +=
					Conflict(
						ours = lines.subList(place.start + 1, place.base).toList(),
						theirs = lines.subList(place.separator + 1, place.end).toList(),
						oursLabel = lines[place.start].label(width),
						theirsLabel = lines[place.end].label(width),
					)
				next = place.end + 1
			}
			if (next < lines.size) parts += Text(lines.subList(next, lines.size).toList())
			return ConflictFile(parts)
		}

		/** Where the conflicts are in [lines]. */
		fun find(lines: List<String>): List<Place> {
			val places = mutableListOf<Place>()
			var i = 0
			while (i < lines.size) {
				val width = lines[i].widthOf(OURS)
				val end = if (width >= MIN_WIDTH && lines[i].isMarker(OURS, width)) endOfConflict(lines, i, width) else null
				if (end == null) {
					i++
					continue
				}
				val separator = (i + 1 until end).first { lines[it].isMarker(SEPARATOR, width) }
				val base = (i + 1 until separator).firstOrNull { lines[it].isMarker(BASE, width) } ?: separator
				places += Place(i, base, separator, end)
				i = end + 1
			}
			return places
		}

		/** The name that the marker in [line] has after it, such as that of a branch. */
		fun labelOf(line: String) = line.label(line.widthOf(line.firstOrNull() ?: ' '))

		private fun endOfConflict(
			lines: List<String>,
			start: Int,
			width: Int,
		): Int? {
			var hasSeparator = false
			for (i in start + 1 until lines.size) {
				when {
					lines[i].isMarker(OURS, width) -> return null
					lines[i].isMarker(SEPARATOR, width) -> hasSeparator = true
					lines[i].isMarker(THEIRS, width) -> return if (hasSeparator) i else null
				}
			}
			return null
		}
	}
}
