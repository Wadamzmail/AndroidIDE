package dev.mutwakil.androidide.lsp.kotlin.utils

/** Leading run of spaces/tabs on the line containing [offset]. */
internal fun leadingIndentAt(
	text: String,
	offset: Int,
): String {
	val lineStart = text.lastIndexOf('\n', offset - 1) + 1
	return text.substring(lineStart, offset).takeWhile { it == ' ' || it == '\t' }
}

/**
 * One indentation level for [text], inferred from its existing lines: a tab if any line is
 * tab-indented, otherwise the smallest positive run of leading spaces, defaulting to a single tab
 * when nothing is indented (the project convention). This keeps generated stubs consistent with the
 * file's own style rather than assuming tabs -- TextEdits bypass the editor's reindent, so the text
 * must be final.
 */
internal fun detectIndentUnit(text: String): String {
	var minSpaces = Int.MAX_VALUE
	for (line in text.splitToSequence('\n')) {
		if (line.isEmpty() || line[0] == '\t') {
			if (line.isNotEmpty()) return "\t"
			continue
		}
		if (line[0] != ' ') continue
		val spaces = line.takeWhile { it == ' ' }.length
		if (spaces in 1 until minSpaces) minSpaces = spaces
	}
	return if (minSpaces == Int.MAX_VALUE) "\t" else " ".repeat(minSpaces)
}
