package io.github.rosemoe.sora.editor.ts

/** Pairs the definitions and references whose names end with the same word, as `method` or `type`. */
internal object LocalsKinds {
	/** The kinds of the captures that have one, by capture index. Both maps are from index to name. */
	fun of(
		definitions: Map<Int, String>,
		references: Map<Int, String>,
	): Map<Int, String> {
		val shared = definitions.values.mapTo(HashSet(), ::lastWord)
		shared.retainAll(references.values.mapTo(HashSet(), ::lastWord))
		return (definitions + references).mapValues { lastWord(it.value) }.filterValues { it in shared }
	}

	private fun lastWord(name: String) = name.substringAfterLast('.')
}
