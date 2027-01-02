package dev.mutwakil.androidide.git.core

/** What the lines of a patch are, for showing them in colors. */
object PatchLines {
	enum class Kind { ADDED, DELETED, HUNK, FILE, OTHER }

	private val hunk = Regex("""^@@ -\d+(?:,(\d+))? \+\d+(?:,(\d+))? @@""")
	private val file = listOf("diff ", "index ", "--- ", "+++ ")

	/**
	 * The kind of each of [lines]. The lines of a hunk are counted, as a deleted line can itself start with two
	 * dashes and look like the name of a file.
	 */
	fun kindsOf(lines: List<String>): List<Kind> {
		var old = 0
		var new = 0
		return lines.map { line ->
			if (old > 0 || new > 0) {
				when (line.firstOrNull()) {
					'+' -> {
						new--
						return@map Kind.ADDED
					}

					'-' -> {
						old--
						return@map Kind.DELETED
					}

					// Editors take the space off the end of an empty line
					' ', '\r', null -> {
						old--
						new--
						return@map Kind.OTHER
					}

					'\\' -> {
						return@map Kind.OTHER
					}

					// A patch that was cut off
					else -> {
						old = 0
						new = 0
					}
				}
			}
			val header = hunk.find(line)
			when {
				header != null -> {
					val (before, after) = header.destructured
					old = before.ifEmpty { "1" }.toIntOrNull() ?: 0
					new = after.ifEmpty { "1" }.toIntOrNull() ?: 0
					Kind.HUNK
				}

				file.any(line::startsWith) -> {
					Kind.FILE
				}

				else -> {
					Kind.OTHER
				}
			}
		}
	}
}
