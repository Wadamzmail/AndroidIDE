package dev.mutwakil.androidide.lsp.java.edits

import dev.mutwakil.androidide.lsp.models.CompletionItem
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor

/**
 * Inserts a member of a narrowed type, replacing the [expression] it is selected from with [replacement].
 * The member exists only with the replacement, so nothing is inserted if the expression is not there.
 */
class SmartCastEditHandler(
	private val expression: String,
	private val replacement: String,
) : BaseJavaEditHandler() {
	override fun performEditsInternal(
		item: CompletionItem,
		editor: CodeEditor,
		text: Content,
		line: Int,
		column: Int,
		index: Int,
	) {
		val memberStart = index - column + getIdentifierStart(text.getLine(line), column)
		val receiver = findReceiver(text, memberStart, expression) ?: return
		val start = text.indexer.getCharPosition(receiver.first)
		val end = text.indexer.getCharPosition(receiver.last + 1)
		val startLine = start.line
		val startColumn = start.column
		val endLine = end.line
		val endColumn = end.column

		text.beginBatchEdit()
		try {
			text.replace(startLine, startColumn, endLine, endColumn, replacement)
			val newColumn = if (endLine == line) startColumn + replacement.length + column - endColumn else column
			val newLine = line - (endLine - startLine)
			val newIndex = index + replacement.length - (receiver.last + 1 - receiver.first)
			super.performEditsInternal(item, editor, text, newLine, newColumn, newIndex)
		} finally {
			text.endBatchEdit()
		}
	}

	companion object {
		/**
		 * Where [expression] is in [text], when all there is from it to [memberStart] is a dot. Whitespace
		 * may be anywhere between the names. Null if there is anything else, such as a comment.
		 */
		fun findReceiver(
			text: CharSequence,
			memberStart: Int,
			expression: String,
		): IntRange? {
			fun skipWhitespace(from: Int): Int {
				var i = from
				while (i > 0 && text[i - 1].isWhitespace()) i--
				return i
			}

			val dot = skipWhitespace(memberStart)
			if (dot == 0 || text[dot - 1] != '.') return null
			val end = skipWhitespace(dot - 1)
			var i = end
			for (char in expression.reversed()) {
				if (i == 0) return null
				if (text[i - 1] != char) {
					i = skipWhitespace(i)
				}
				if (i == 0 || text[i - 1] != char) return null
				i--
				if (char == '.') {
					i = skipWhitespace(i)
				}
			}
			val before = skipWhitespace(i)
			val isWhole =
				(i == 0 || !Character.isJavaIdentifierPart(text[i - 1])) && (before == 0 || text[before - 1] != '.')
			return if (isWhole) i until end else null
		}
	}
}
