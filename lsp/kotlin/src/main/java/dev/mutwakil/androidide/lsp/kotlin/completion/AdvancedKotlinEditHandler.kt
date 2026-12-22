package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.compiler.index.UnpinnedKtFileAccess
import dev.mutwakil.androidide.lsp.kotlin.compiler.read
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.TextEdit
import dev.mutwakil.androidide.lsp.util.RewriteHelper
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import org.jetbrains.kotlin.psi.KtFile
import org.slf4j.LoggerFactory

internal abstract class AdvancedKotlinEditHandler(
	protected val analysisContext: AnalysisContext,
) : BaseKotlinEditHandler() {
	companion object {
		private val logger = LoggerFactory.getLogger(AdvancedKotlinEditHandler::class.java)
	}

	@OptIn(UnpinnedKtFileAccess::class)
	override fun performEdits(
		item: CompletionItem,
		editor: CodeEditor,
		text: Content,
		line: Int,
		column: Int,
		index: Int,
	) {
		// PSI-only, on the UI thread, after completion has already returned: there is no analysis to
		// keep coherent, and pinning here would block the UI thread on a refresh. The read lock still
		// matters: an in-place refresh mutates this same instance under project.write. The editor is
		// changed only after the lock is released, so no listener it fires can run under it.
		val env = analysisContext.env
		val editorText = text.toString()
		val edits =
			env.project.read {
				env.ktSymbolIndex.peekLiveKtFile(analysisContext.file)?.let { managedFile ->
					if (managedFile.text != editorText) {
						logger.warn(
							"Unable to perform advanced Kotlin edit: live PSI text differs from editor text (file={}, psiLength={}, editorLength={})",
							analysisContext.file,
							managedFile.textLength,
							editorText.length,
						)
						null
					} else {
						context(analysisContext) { computeEdits(managedFile, item) }
					}
				}
			}
		if (edits == null) {
			logger.error("Unable to perform edit. Live PSI is unavailable or does not match the editor document.")
			return
		}

		if (edits.isNotEmpty()) {
			RewriteHelper.performEdits(edits, editor)
		}

		if (item.command != null) {
			executeCommand(editor, item.command)
		}
	}

	/** The edits applying [item] makes to [ktFile]; runs under project.read, so it must not touch the editor. */
	context(ctx: AnalysisContext)
	abstract fun computeEdits(
		ktFile: KtFile,
		item: CompletionItem,
	): List<TextEdit>
}
