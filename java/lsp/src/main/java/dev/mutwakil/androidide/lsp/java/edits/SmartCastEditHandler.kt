package dev.mutwakil.androidide.lsp.java.edits

import dev.mutwakil.androidide.lsp.models.CompletionItem
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor

/** Inserts a member of a narrowed type, replacing the [expression] it is selected from with [replacement]. */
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
		val before = text.getLine(line)
		val memberStart = getIdentifierStart(before, column)
		val start = memberStart - expression.length - 1
		// The line may have changed since the completion was computed.
		if (start < 0 || before.substring(start, memberStart) != "$expression.") {
			super.performEditsInternal(item, editor, text, line, column, index)
			return
		}

		text.beginBatchEdit()
		try {
			text.replace(line, start, line, memberStart - 1, replacement)
			val shift = replacement.length - expression.length
			super.performEditsInternal(item, editor, text, line, column + shift, index + shift)
		} finally {
			text.endBatchEdit()
		}
	}
}
