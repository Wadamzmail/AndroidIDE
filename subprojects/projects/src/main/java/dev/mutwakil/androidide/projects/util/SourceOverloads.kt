package dev.mutwakil.androidide.projects.util

/** Finds the source of a compiled Java method among its overloads, by the types of the parameters. */
object SourceOverloads {
	private val ANNOTATION = Regex("""@[\w.]+(?:\([^()]*\))?\s*""")

	/**
	 * The one of [candidates] that takes [compiled], the types with their packages. [typesOf] gives a
	 * candidate's types as its file writes them, and [imports] the classes that file imports by name.
	 * [typeParametersOf] gives the type parameters in scope there, which hide classes of the same name.
	 * Null when several could be meant.
	 */
	fun <T : Any> find(
		candidates: List<T>,
		compiled: List<String>,
		imports: Collection<String>,
		typeParametersOf: (T) -> Collection<String> = { emptyList() },
		typesOf: (T) -> List<String>,
	): T? {
		val sameCount = candidates.filter { typesOf(it).size == compiled.size }
		val erased = compiled.map(::erase)

		fun matching(isMatch: (written: String, compiled: String) -> Boolean) =
			sameCount.filter { candidate ->
				val visible = typeParametersOf(candidate).let { hidden -> imports.filterNot { it.substringAfterLast('.') in hidden } }
				typesOf(candidate).map { qualify(erase(it), visible) }.zip(erased).all { (written, type) -> isMatch(written, type) }
			}

		val exact = matching { written, type -> written == type }
		if (exact.isNotEmpty()) return exact.singleOrNull()
		// A class of the same package or of a star import is written without its package.
		val similar = matching { written, type -> written == type || type.endsWith(".$written") }
		// The sources can be of another version than the binary.
		return if (similar.isNotEmpty()) similar.singleOrNull() else sameCount.singleOrNull()
	}

	private fun qualify(
		type: String,
		imports: Collection<String>,
	): String {
		val first = type.substringBefore('.').substringBefore('[')
		val import = imports.firstOrNull { it.substringAfterLast('.') == first } ?: return type
		return import + type.removePrefix(first)
	}

	/** [type] without annotations and type arguments; its array dimensions stay. */
	internal fun erase(type: String): String {
		var depth = 0
		return buildString {
			for (char in type.replace(ANNOTATION, "")) {
				if (char == '<') depth++
				if (depth == 0 && !char.isWhitespace()) append(char)
				if (char == '>') depth--
			}
		}.replace("...", "[]")
	}
}
