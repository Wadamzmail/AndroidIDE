package dev.mutwakil.androidide.lsp.kotlin.selection

import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.utils.toRange
import dev.mutwakil.androidide.lsp.models.ExpandSelectionParams
import dev.mutwakil.androidide.models.Range
import org.jetbrains.kotlin.com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.siblings

private val OPENING = setOf(KtTokens.LBRACE, KtTokens.LPAR, KtTokens.LBRACKET, KtTokens.LT, KtTokens.OPEN_QUOTE)
private val CLOSING = setOf(KtTokens.RBRACE, KtTokens.RPAR, KtTokens.RBRACKET, KtTokens.GT, KtTokens.CLOSING_QUOTE)

/** The selection of [params] grown to the next enclosing piece of code, or itself when nothing encloses it. */
context(env: AbstractCompilationEnvironment)
internal suspend fun expandSelectionOf(params: ExpandSelectionParams): Range {
	val selection = params.selection
	if (selection.start.index < 0 || selection.end.index < 0) return selection
	return env.ktSymbolIndex.withLiveKtFileAsync(params.file) { live ->
		// Offsets into text the user has changed since would select something unrelated.
		if (live.isStale) return@withLiveKtFileAsync null
		live.read { ktFile ->
			val start = minOf(selection.start.index, selection.end.index)
			val end = maxOf(selection.start.index, selection.end.index)
			expand(ktFile, TextRange(start, end))?.toRange(ktFile)
		}
	} ?: selection
}

/** The smallest range of [file]'s code that contains [selection] and more, or null. Pure PSI. */
internal fun expand(
	file: KtFile,
	selection: TextRange,
): TextRange? {
	if (selection.endOffset > file.textLength) return null
	return generateSequence(elementAt(file, selection)) { if (it is KtFile) null else it.parent }
		.flatMap(::rangesOf)
		.firstOrNull { it != selection && it.contains(selection) }
}

private fun elementAt(
	file: KtFile,
	selection: TextRange,
): PsiElement {
	val offset = selection.startOffset
	val after = file.findElementAt(offset)
	// A caret right behind a word belongs to the word, not to the space or bracket that follows.
	if (selection.isEmpty && offset > 0 && (after == null || !isWord(after))) {
		file.findElementAt(offset - 1)?.takeIf(::isWord)?.let { return it }
	}
	return after ?: file
}

private fun isWord(leaf: PsiElement) = leaf.text.first().let { it.isLetterOrDigit() || it == '_' || it == '`' }

/** What [element] offers to select, smallest first. */
private fun rangesOf(element: PsiElement): Sequence<TextRange> =
	when {
		// Blank lines are not worth a step of their own.
		element is PsiWhiteSpace -> emptySequence()

		else -> sequenceOf(insideBrackets(element), withoutComments(element), element.textRange)
	}.filterNotNull().filterNot(TextRange::isEmpty)

/** The content of `{ }`, `( )`, `[ ]`, `< >` or quotes that [element] consists of or ends with. */
private fun insideBrackets(element: PsiElement): TextRange? {
	val close = element.lastChild?.takeIf { it.node.elementType in CLOSING } ?: return null
	val open = close.siblings(forward = false).firstOrNull { it.node.elementType in OPENING } ?: return null
	// Spaces inside a string are part of it.
	if (element is KtStringTemplateExpression) return TextRange(open.textRange.endOffset, close.textRange.startOffset)
	val first = open.siblings(withItself = false).first { it !is PsiWhiteSpace }
	val last = close.siblings(forward = false, withItself = false).first { it !is PsiWhiteSpace }
	return if (first == close) null else TextRange(first.textRange.startOffset, last.textRange.endOffset)
}

/** A declaration owns the KDoc above it, but is worth selecting alone first. */
private fun withoutComments(element: PsiElement): TextRange? {
	if (element !is KtDeclaration || element.firstChild !is KDoc) return null
	val first = element.firstChild.siblings(withItself = false).firstOrNull { it !is PsiWhiteSpace } ?: return null
	return TextRange(first.textRange.startOffset, element.textRange.endOffset)
}
