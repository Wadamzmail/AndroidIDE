package dev.mutwakil.androidide.editor.ui

import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticProvider
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.widget.CodeEditor

/**
 * The language server's diagnostics for [editor].
 *
 * sora merges the diagnostics of every provider into a container that does not move them when the text
 * changes, so they are moved here. The merged container holds the same regions.
 */
internal class EditorDiagnostics(
	private val editor: CodeEditor,
) : DiagnosticProvider {
	private val container = DiagnosticsContainer()

	init {
		editor.registerDiagnosticProvider(this)
		editor.subscribeEvent(ContentChangeEvent::class.java) { event, _ -> onTextChanged(event) }
	}

	override fun provideDiagnostics(container: DiagnosticsContainer) = container.addDiagnostics(this.container.regions)

	fun set(regions: Collection<DiagnosticRegion>) {
		container.setDiagnostics(regions)
		editor.invalidateDiagnostics()
	}

	private fun onTextChanged(event: ContentChangeEvent) {
		val count = container.regions.size
		if (count == 0) return
		when (event.action) {
			ContentChangeEvent.ACTION_INSERT -> container.shiftOnInsert(event.changeStart.index, event.changeEnd.index)
			ContentChangeEvent.ACTION_DELETE -> container.shiftOnDelete(event.changeStart.index, event.changeEnd.index)
			else -> container.reset()
		}
		// Those whose text is gone must leave the merged container too.
		if (container.regions.size != count) editor.invalidateDiagnostics()
	}
}
