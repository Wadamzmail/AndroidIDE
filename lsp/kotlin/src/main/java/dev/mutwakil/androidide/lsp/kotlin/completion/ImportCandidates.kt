package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

internal data class ImportCandidate(
	val name: String,
	val symbol: JvmSymbol? = null,
	val isPackage: Boolean = false,
)

internal data class ImportPathAtCaret(
	val parentPath: String,
	val currentSegment: String,
)

/** Resolves the package qualifier and current segment from the PSI path containing the placeholder. */
internal fun List<String>.importPathAtPlaceholder(): ImportPathAtCaret? {
	val currentIndex = indexOfFirst { it.contains(KT_COMPLETION_PLACEHOLDER) }
	if (currentIndex < 0) return null

	return ImportPathAtCaret(
		parentPath = take(currentIndex).joinToString("."),
		currentSegment = this[currentIndex],
	)
}

context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.collectImportCompletions(
	directive: KtImportDirective,
	to: MutableList<CompletionItem>,
) {
	for (candidate in importCandidates(directive)) {
		abortIfCancelled()
		to += importCandidateToCompletionItem(candidate) ?: continue
	}
}

context(ctx: AnalysisContext)
internal fun KaSession.importCandidateToCompletionItem(candidate: ImportCandidate): CompletionItem? {
	val symbol = candidate.symbol
	if (!candidate.isPackage && symbol == null) return null

	val item = KotlinCompletionItem().apply {
		ideLabel = candidate.name
		completionKind = if (candidate.isPackage) CompletionItemKind.MODULE else symbol!!.toCompletionItemKind()
		matchLevel = memoizedMatchLevel(ctx.matchLevelCache, candidate.name, ctx.partial)
		ideSortText = "0${candidate.name}"
	}
	if (symbol != null) item.detail = symbol.fqName
	return item
}

private fun JvmSymbol.toCompletionItemKind(): CompletionItemKind =
	when (kind) {
		JvmSymbolKind.CLASS,
		JvmSymbolKind.OBJECT,
		JvmSymbolKind.COMPANION_OBJECT,
		JvmSymbolKind.DATA_CLASS,
		JvmSymbolKind.VALUE_CLASS,
		JvmSymbolKind.SEALED_CLASS,
		JvmSymbolKind.TYPE_ALIAS -> CompletionItemKind.CLASS
		JvmSymbolKind.INTERFACE, JvmSymbolKind.SEALED_INTERFACE -> CompletionItemKind.INTERFACE
		JvmSymbolKind.ENUM -> CompletionItemKind.ENUM
		JvmSymbolKind.ENUM_ENTRY -> CompletionItemKind.ENUM_MEMBER
		JvmSymbolKind.ANNOTATION_CLASS -> CompletionItemKind.ANNOTATION_TYPE
		JvmSymbolKind.FUNCTION, JvmSymbolKind.EXTENSION_FUNCTION -> CompletionItemKind.FUNCTION
		JvmSymbolKind.CONSTRUCTOR -> CompletionItemKind.CONSTRUCTOR
		JvmSymbolKind.PROPERTY, JvmSymbolKind.EXTENSION_PROPERTY -> CompletionItemKind.PROPERTY
		JvmSymbolKind.FIELD -> CompletionItemKind.FIELD
		JvmSymbolKind.FILE_FACADE -> CompletionItemKind.NONE
	}

private const val IMPORT_CANDIDATE_LIMIT = 100
private const val IMPORT_SYMBOL_FETCH_LIMIT = 300
private const val PACKAGE_VISIBILITY_SCAN_LIMIT = 2_000

/**
 * Finds the next package or declaration segment for an import directive.
 *
 * The import path is read from Kotlin PSI rather than reparsing directive text. The PSI name at the caret
 * contains the completion placeholder; [AnalysisContext.partial] supplies the text before the caret.
 */
context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.importCandidates(directive: KtImportDirective): List<ImportCandidate> {
	abortIfCancelled()

	val reference = directive.importedReference ?: return emptyList()
	val pathAtCaret = reference.importPathSegments().importPathAtPlaceholder() ?: return emptyList()
	val parentPath = pathAtCaret.parentPath
	val partial = ctx.partial
	val currentPackage =
		ctx.ktElement.containingKtFile.packageDirective
			?.fqName
			?.asString()
	val visibility = env.symbolVisibilityChecker.forUseSite(useSiteModule)
	val candidates = LinkedHashMap<String, ImportCandidate>()

	fun hasVisibleDeclaration(
		index: JvmSymbolIndex,
		packageName: String,
	): Boolean {
		val pending = ArrayDeque<String>()
		val visited = mutableSetOf<String>()
		pending.add(packageName)

		while (pending.isNotEmpty() && visited.size < PACKAGE_VISIBILITY_SCAN_LIMIT) {
			abortIfCancelled()
			val current = pending.removeFirst()
			if (!visited.add(current)) continue

			if (
				index.findClassifiersInPackage(current, limit = 0).any { symbol ->
					abortIfCancelled()
					symbol.isTopLevel && visibility.isVisible(symbol, useSitePackage = currentPackage)
				}
			) {
				return true
			}

			if (
				index.findTopLevelCallablesInPackage(current, limit = 0).any { symbol ->
					abortIfCancelled()
					visibility.isVisible(symbol, useSitePackage = currentPackage)
				}
			) {
				return true
			}

			pending.addAll(index.subpackages(current, null))
		}
		return false
	}

	for (index in env.unimportedSymbolIndexes) {
		abortIfCancelled()

		for (subpackage in index.subpackages(parentPath, null)) {
			abortIfCancelled()
			val name = subpackage.substringAfterLast('.')
			if (!name.startsWith(partial, ignoreCase = true)) continue
			if (!hasVisibleDeclaration(index, subpackage)) continue

			candidates.putIfAbsent(
				"package:$name",
				ImportCandidate(name = name, isPackage = true),
			)
		}

		val classifiers =
			index.findClassifiersInPackage(
				packageName = parentPath,
				namePrefix = partial,
				limit = IMPORT_SYMBOL_FETCH_LIMIT,
			)
		for (symbol in classifiers) {
			abortIfCancelled()
			if (!symbol.isTopLevel || symbol.packageName == currentPackage) continue
			if (!visibility.isVisible(symbol, useSitePackage = currentPackage)) continue
			candidates.putIfAbsent(
				"symbol:${symbol.fqName}",
				ImportCandidate(name = symbol.shortName, symbol = symbol),
			)
		}

		val callables =
			index.findTopLevelCallablesInPackage(
				packageName = parentPath,
				namePrefix = partial,
				limit = IMPORT_SYMBOL_FETCH_LIMIT,
			)
		for (symbol in callables) {
			abortIfCancelled()
			if (symbol.packageName == currentPackage) continue
			if (!visibility.isVisible(symbol, useSitePackage = currentPackage)) continue
			candidates.putIfAbsent(
				"symbol:${symbol.fqName}",
				ImportCandidate(name = symbol.shortName, symbol = symbol),
			)
		}
	}

	return candidates.values
		.sortedWith(
			compareBy<ImportCandidate> { !it.isPackage }
				.thenBy { it.name.lowercase() },
		)
		.take(IMPORT_CANDIDATE_LIMIT)
}

/** Returns the import's qualified-name components directly from its PSI expression tree. */
internal fun KtExpression.importPathSegments(): List<String> =
	when (this) {
		is KtDotQualifiedExpression -> receiverExpression.importPathSegments() + selectorExpression?.importPathSegments().orEmpty()
		is KtNameReferenceExpression -> listOf(referencedName)
		else -> emptyList()
	}
