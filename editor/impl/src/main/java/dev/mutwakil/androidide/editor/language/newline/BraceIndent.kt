package dev.mutwakil.androidide.editor.language.newline

/**
 * Indentation of the line started by Enter in Java and Kotlin, computed from the text above the
 * cursor only. The syntax tree is of no help here: it does not have the new line yet, and the lines
 * below the cursor say nothing about how deep the new line belongs.
 */
object BraceIndent {
	private val CONDITION_KEYWORD = Regex("""^((\}\s*)?else\s+)?(if|for|while)\s*(?=\()""")
	private val BARE_ELSE = Regex("""^(\}\s*)?else$""")

	/**
	 * Columns to add to the indentation in front of the cursor. Negative when the new line belongs
	 * further left than the current one.
	 *
	 * @param lineAt Returns the text of a line.
	 */
	fun advance(
		lineAt: (Int) -> CharSequence,
		line: Int,
		column: Int,
		tabSize: Int,
	): Int {
		val scanner = Scanner()
		val code = ArrayList<String>(line + 1)
		// For each line, the earliest line whose bracket it closes.
		val closes = IntArray(line + 1) { it }
		for (index in 0..line) {
			val text = lineAt(index).let { if (index == line) it.subSequence(0, column) else it }
			code +=
				scanner.scan(text, index) { openedAt ->
					closes[index] = minOf(closes[index], openedAt)
				}
		}

		val current = lineAt(line).subSequence(0, column).toString()
		val currentIndent = columns(current, tabSize)
		val trimmed = code[line].trim()
		val unit = indentUnit(lineAt, line + 1, tabSize)

		if (scanner.inBlockComment) {
			// Line the following '*' up with the one of the opening "/**".
			return if (current.trim().startsWith("/*")) 1 else 0
		}
		if (scanner.inRawString || trimmed.isEmpty()) {
			return 0
		}
		if (trimmed.last() in "{([" || trimmed.endsWith("->") || trimmed.endsWith("=")) {
			return unit
		}
		if (isBracelessHeader(trimmed)) {
			return unit
		}

		// The code from the line which opened what [end] closes, up to [end].
		fun statement(end: Int) = (closes[end]..end).joinToString(" ") { code[it].trim() }

		val closedFrom = closes[line]
		if (closedFrom < line) {
			// A condition which ends here still has its body to come.
			val body = if (isBracelessHeader(statement(line))) unit else 0
			return columns(lineAt(closedFrom), tabSize) + body - currentIndent
		}

		// The single statement of a braceless block, or the end of a chain of calls, returns to
		// the line which started it.
		var start = line
		if (trimmed.startsWith(".") && trimmed.endsWith(";")) {
			while (start > 0 && code[start].trim().startsWith(".")) start--
		}
		val previous = (start - 1 downTo 0).firstOrNull { code[it].isNotBlank() }
		if (previous != null && isBracelessHeader(statement(previous))) {
			start = closes[previous]
		}
		return columns(lineAt(start), tabSize) - currentIndent
	}

	/** Whether [code] is an `if`, `for`, `while` or `else` whose body is still to come. */
	private fun isBracelessHeader(code: String): Boolean {
		if (BARE_ELSE.matches(code)) return true
		val keyword = CONDITION_KEYWORD.find(code) ?: return false
		var depth = 0
		for (index in keyword.range.last + 1 until code.length) {
			when (code[index]) {
				'(' -> depth++

				// The header ends where its condition does; anything after it is the body.
				')' -> if (--depth == 0) return index == code.lastIndex
			}
		}
		return false
	}

	/**
	 * The smallest space indentation used in the first [lineCount] lines, or [tabSize] if the text
	 * is indented with tabs or not at all.
	 */
	fun indentUnit(
		lineAt: (Int) -> CharSequence,
		lineCount: Int,
		tabSize: Int,
	): Int {
		var smallest = Int.MAX_VALUE
		val scanner = Scanner()
		for (index in 0 until lineCount) {
			val text = lineAt(index)
			// The spaces in a multiline string or a comment are not the file's indentation.
			val inLiteral = scanner.inRawString || scanner.inBlockComment
			scanner.scan(text, index) {}
			if (inLiteral) continue
			if (text.startsWith('\t')) return tabSize
			var spaces = 0
			while (spaces < text.length && text[spaces] == ' ') spaces++
			if (spaces == text.length) continue
			if (spaces in 2 until smallest) smallest = spaces
		}
		return if (smallest == Int.MAX_VALUE) tabSize else smallest
	}

	private fun columns(
		text: CharSequence,
		tabSize: Int,
	): Int {
		var columns = 0
		for (char in text) {
			columns +=
				when (char) {
					' ' -> 1
					'\t' -> tabSize
					else -> break
				}
		}
		return columns
	}

	/** Blanks out comments and literals and tracks the open brackets, one line at a time. */
	private class Scanner {
		var inBlockComment = false
			private set
		var inRawString = false
			private set
		private val openedAt = ArrayList<Int>()

		fun scan(
			text: CharSequence,
			line: Int,
			onClose: (openedAtLine: Int) -> Unit,
		): String {
			val code = StringBuilder(text.length)
			var index = 0
			var quote: Char? = null

			fun at(token: String) = text.startsWith(token, index)

			while (index < text.length) {
				val char = text[index]
				when {
					inBlockComment -> {
						if (at("*/")) {
							inBlockComment = false
							index++
						}
					}

					inRawString -> {
						if (at("\"\"\"")) {
							inRawString = false
							index += 2
						}
					}

					quote != null -> {
						if (char == '\\') {
							index++
						} else if (char == quote) {
							quote = null
							code.append(char)
						}
					}

					at("//") -> {
						break
					}

					at("/*") -> {
						inBlockComment = true
						index++
					}

					at("\"\"\"") -> {
						inRawString = true
						code.append('"')
						index += 2
					}

					else -> {
						code.append(char)
						when (char) {
							'"', '\'' -> quote = char
							'{', '(', '[' -> openedAt.add(line)
							'}', ')', ']' -> openedAt.removeLastOrNull()?.let(onClose)
						}
					}
				}
				index++
			}
			return code.toString()
		}
	}
}
