package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.MatchLevel
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.symbols.valueParameters
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Completes Kotlin double-colon expressions:
 * - the `class` keyword in class literals (`Type::class`);
 * - callable references to members (`instance::member` and `Type::member`).
 *
 * This provider intentionally leaves the following dot expression to ordinary member completion,
 * which is responsible for JVM extensions such as `Type::class.java`.
 */
context(ctx: AnalysisContext)
internal fun KaSession.collectGenericCompletions(to: MutableList<CompletionItem>): Boolean {
    val expression = ctx.psiElement.getParentOfType<KtCallableReferenceExpression>(strict = false)
        ?: return false
    val reference = expression.callableReference
    val offset = ctx.psiElement.textRange.startOffset
    if (offset < reference.textRange.startOffset || offset > reference.textRange.endOffset) {
        return false
    }

    abortIfCancelled()

    if ("class".startsWith(ctx.partial, ignoreCase = false)) {
        to += keywordItem("class", CompletionItemKind.KEYWORD, ctx.partial)
    }

    val receiver = expression.receiverExpression ?: return true
    val candidates = mutableListOf<KaCallableSymbol>()

    val receiverName = receiver as? KtNameReferenceExpression
    val classReceiver = receiverName?.mainReference?.resolveToSymbol() as? KaClassSymbol
    if (classReceiver != null) {
        classReceiver.memberScope.callables { name -> matchesGenericName(name, ctx.partial) }
            .filterIsInstance<KaCallableSymbol>()
            .forEach(candidates::add)
    } else {
        val receiverType = receiver.expressionType
        if (receiverType != null) {
            val members = memberCompletionSymbols(receiver, isSafeCall = false) { name ->
                matchesGenericName(name, ctx.partial)
            }
            members?.members?.filterIsInstance<KaCallableSymbol>()?.forEach(candidates::add)
        }
    }

    candidates.distinctBy { it.callableId to it.name }.forEach { symbol ->
        abortIfCancelled()
        val name = symbol.name?.asString() ?: return@forEach
        val item = KotlinCompletionItem().apply {
            ideLabel = name
            matchLevel = CompletionItem.matchLevel(name, ctx.partial)
            completionKind = when (symbol) {
                is KaNamedFunctionSymbol -> CompletionItemKind.METHOD
                is KaPropertySymbol -> CompletionItemKind.PROPERTY
                else -> CompletionItemKind.NONE
            }
            detail = when (symbol) {
                is KaNamedFunctionSymbol -> {
                    val parameters = symbol.valueParameters.joinToString(", ") {
                        "${it.name.asString()}: ${renderName(it.returnType)}"
                    }
                    "$name($parameters)"
                }
                is KaPropertySymbol -> "$name: ${renderName(symbol.returnType)}"
                else -> name
            }
            // A callable reference names a callable; it must not insert an invocation.
            insertText = name
        }
        if (item.matchLevel != MatchLevel.NO_MATCH) to += item
    }
    return true
}

private fun matchesGenericName(name: Name, partial: String): Boolean =
    CompletionItem.matchLevel(name.asString(), partial) != MatchLevel.NO_MATCH

private fun keywordItem(
    name: String,
    kind: CompletionItemKind,
    partial: String,
): CompletionItem = KotlinCompletionItem().apply {
    ideLabel = name
    completionKind = kind
    matchLevel = CompletionItem.matchLevel(name, partial)
    insertText = name
}

private fun renderName(type: KaType): String = type.toString()
