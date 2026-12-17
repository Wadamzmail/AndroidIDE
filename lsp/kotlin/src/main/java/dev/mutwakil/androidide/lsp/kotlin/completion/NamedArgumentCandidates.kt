package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.InsertTextFormat
import dev.mutwakil.androidide.lsp.models.MatchLevel
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

/**
 * Adds named-argument candidates for the call enclosing [offset].
 *
 * This runs inside the completion request's existing analysis session. In particular, do not start
 * another analysis here: the call must be resolved against the same dangling PSI variant used to
 * build the surrounding completion context.
 */
context(ctx: AnalysisContext)
internal fun KaSession.collectNamedArgumentCompletions(
    offset: Int,
    to: MutableList<CompletionItem>,
) {
    abortIfCancelled()

    val call = findEnclosingCall(ctx.ktFile, offset) ?: return
    val argument = ctx.psiElement.getParentOfType<KtValueArgument>(strict = false) ?: return
    val argumentList = call.valueArgumentList ?: return

    if (argument.parent !== argumentList) return

    val functionSymbol = resolveCalleeSymbol(call) ?: return
    val editingName = argument.isNamed()
    val suppliedArguments =
        argumentList.arguments
            .asSequence()
            .filter { it !== argument }
            .mapNotNull { it.getArgumentName()?.asName?.asString() }
            .toHashSet()

    functionSymbol.valueParameters
        .asSequence()
        .filter { it.name.asString() !in suppliedArguments }
        .forEach { parameter ->
            abortIfCancelled()

            val name = parameter.name.asString()
            val item = KotlinCompletionItem().apply {
                ideLabel = if (editingName) name else "$name ="
                detail = renderName(parameter.returnType)
                completionKind = CompletionItemKind.VARIABLE
                matchLevel = CompletionItem.matchLevel(name, ctx.partial)
                sortText = "0$name"
                insertTextFormat = InsertTextFormat.SNIPPET
                insertText = if (editingName) name else "$name = \$0"
            }

            to += item
        }
}

private fun findEnclosingCall(
    file: KtFile,
    offset: Int,
): KtCallElement? {
    val element =
        file.findElementAt(offset)
            ?: file.findElementAt((offset - 1).coerceAtLeast(0))
            ?: return null

    return element.getParentOfType<KtCallElement>(strict = false)
}

private fun KaSession.resolveCalleeSymbol(call: KtCallElement): KaFunctionSymbol? {
    abortIfCancelled()

    val candidates =
        call.resolveToCallCandidates()
            .mapNotNull { info ->
                (info.candidate as? KaFunctionCall<*>)?.let { it to info.isInBestCandidates }
            }

    val bestCandidate =
        candidates.firstOrNull { it.second }?.first
            ?: candidates.firstOrNull()?.first

    return bestCandidate?.symbol
        ?: call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol
}
