package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.api.describeSnippet
import dev.mutwakil.androidide.lsp.kotlin.signaturehelp.findEnclosingCall
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.InsertTextFormat
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded

/**
 * Adds named-argument candidates for the call enclosing [offset].
 *
 * This runs inside the completion request's existing analysis session. In particular, do not start
 * another analysis here: the call must be resolved against the same dangling PSI variant used to
 * build the surrounding completion context.
 */
@OptIn(KaExperimentalApi::class)
context(ctx: AnalysisContext)
internal fun KaSession.collectNamedArgumentCompletions(
	offset: Int,
	to: MutableList<CompletionItem>,
) {
	abortIfCancelled()

	val call = findEnclosingCall(ctx.ktElement.containingKtFile, offset) ?: return
	val argument = ctx.psiElement.getParentOfType<KtValueArgument>(strict = false) ?: return
	val argumentList = call.valueArgumentList ?: return

	if (argument.parent !== argumentList) return

	val argumentName = argument.getArgumentName()?.referenceExpression
	val editingName = argumentName != null && offset.isWithin(argumentName)
	if (!editingName && !argument.isCompletionExpressionPosition(offset)) return

	val candidates = resolveCalleeCandidates(call)
	if (candidates.isEmpty()) return

	val suppliedNamedArguments =
		argumentList.arguments
			.asSequence()
			.filter { it !== argument }
			.mapNotNull { it.getArgumentName()?.asName?.asString() }
			.toHashSet()
	val emittedNames = mutableSetOf<String>()

	for (functionCall in candidates) {
		abortIfCancelled()

		val functionSymbol = functionCall.symbol
		if (functionSymbol.origin == KaSymbolOrigin.JAVA_SOURCE ||
			functionSymbol.origin == KaSymbolOrigin.JAVA_LIBRARY
		) {
			continue
		}
		if ((functionSymbol as? KaNamedFunctionSymbol)?.isBuiltinFunctionInvoke == true) continue

		val suppliedArguments = suppliedNamedArguments.toMutableSet()
		val argumentIndex = argumentList.arguments.indexOf(argument)
		val followingPositionalParameterIndices = mutableListOf<Int>()
		for ((index, otherArgument) in argumentList.arguments.withIndex()) {
			if (otherArgument === argument || otherArgument.isNamed()) continue

			val expression = otherArgument.getArgumentExpression() ?: continue
			val parameterName = functionCall.argumentMapping[expression]?.name?.asString() ?: continue
			val parameterIndex =
				functionSymbol.valueParameters.indexOfFirst { it.name.asString() == parameterName }
			if (parameterIndex < 0) continue

			suppliedArguments.add(parameterName)
			if (index > argumentIndex) followingPositionalParameterIndices.add(parameterIndex)
		}

		for (lambdaArgument in call.lambdaArguments) {
			val expression = lambdaArgument.getArgumentExpression() ?: continue
			functionCall.argumentMapping[expression]?.name?.asString()?.let(suppliedArguments::add)
		}

		for ((parameterIndex, parameter) in functionSymbol.valueParameters.withIndex()) {
			abortIfCancelled()

			val name = parameter.name.asString()
			if (name in suppliedArguments ||
				followingPositionalParameterIndices.any { parameterIndex >= it } ||
				!emittedNames.add(name)
			) continue

			val insertionName = name.quoteIfNeeded()
			val snippetName = insertionName.replace("\\", "\\\\").replace("$", "\\$").replace("`", "\\`")
			val item =
				KotlinCompletionItem(
					editHandler = NamedArgumentEditHandler(),
				).apply {
				ideLabel = if (editingName) name else "$name ="
				detail = renderName(parameter.returnType)
				completionKind = CompletionItemKind.VARIABLE
				matchLevel = CompletionItem.matchLevel(name, ctx.partial)
				ideSortText = "0$name"
				insertTextFormat = InsertTextFormat.SNIPPET
				snippetDescription = describeSnippet(ctx.partial)
				insertText = if (editingName) snippetName else "$snippetName = \$0"
			}

			to += item
		}
	}
}

private fun Int.isWithin(element: org.jetbrains.kotlin.com.intellij.psi.PsiElement): Boolean =
	this >= element.textRange.startOffset && this <= element.textRange.endOffset

private fun KtValueArgument.isCompletionExpressionPosition(offset: Int): Boolean {
	if (isNamed() || getSpreadElement() != null) return false

	val expression = getArgumentExpression() ?: return offset.isWithin(this)
	return expression is KtSimpleNameExpression && offset.isWithin(expression)
}

private fun KaSession.resolveCalleeCandidates(call: KtCallElement): List<KaFunctionCall<*>> {
	abortIfCancelled()

	val candidates =
		call.resolveToCallCandidates()
			.mapNotNull { info ->
				(info.candidate as? KaFunctionCall<*>)?.let { it to info.isInBestCandidates }
			}
			.sortedByDescending { it.second }
			.map { it.first }

	return candidates.ifEmpty {
		call.resolveToCall()?.successfulFunctionCallOrNull()?.let(::listOf) ?: emptyList()
	}
}

/**
 * Replaces the remainder of the identifier when a named-argument completion is accepted mid-name.
 */
/**
 * Returns the range of the backtick-quoted identifier containing [column], including delimiters.
 *
 * Scanning the full document preserves lexical state across lines and allows the scanner to
 * distinguish code inside string-template expressions from ordinary string contents.
 */
internal fun findQuotedIdentifierRange(source: CharSequence, column: Int): IntRange? {
	if (column !in 0..source.length) return null

	val lexer = KotlinLexer()
	lexer.start(source.toString())
	while (lexer.tokenType != null) {
		val tokenType = lexer.tokenType
		val tokenStart = lexer.tokenStart
		val tokenEnd = lexer.tokenEnd
		if (tokenType == KtTokens.IDENTIFIER &&
			tokenStart < tokenEnd &&
			source[tokenStart] == '`' &&
			source[tokenEnd - 1] == '`' &&
			column in (tokenStart + 1)..tokenEnd
		) {
			return tokenStart until tokenEnd
		}
		lexer.advance()
	}

	return null
}

private class NamedArgumentEditHandler : BaseKotlinEditHandler() {

	protected override fun insertSnippet(
		item: CompletionItem,
		editor: CodeEditor,
		text: Content,
		line: Int,
		column: Int,
		index: Int,
	) {
		val lineText = text.getLine(line)
		val document = text.toString()
		val lineStart = text.getCharIndex(line, 0)
		val quotedRange =
			findQuotedIdentifierRange(document, lineStart + column)?.let {
				(it.first - lineStart)..(it.last - lineStart)
			}

		if (quotedRange != null) {
			val openingIndex = index - (column - quotedRange.first)
			val closingIndex = index + (quotedRange.last - column)
			text.delete(openingIndex, closingIndex + 1)
			item.snippetDescription = describeSnippet("")
			super.insertSnippet(item, editor, text, line, quotedRange.first, openingIndex)
			return
		}

		var suffixEnd = column
		while (suffixEnd < lineText.length && Character.isJavaIdentifierPart(lineText[suffixEnd])) {
			suffixEnd++
		}

		if (suffixEnd > column) {
			text.delete(index, index + suffixEnd - column)
		}

		super.insertSnippet(item, editor, text, line, column, index)
	}
}
