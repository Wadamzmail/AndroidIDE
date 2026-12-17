package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtImportDirective

internal data class ImportQualifiedNameCandidate(
	val name: String,
	val symbol: JvmSymbol? = null,
	val isPackage: Boolean = false,
)

private const val IMPORT_CANDIDATE_LIMIT = 100
private const val IMPORT_SYMBOL_FETCH_LIMIT = 300
private const val PACKAGE_VISIBILITY_SCAN_LIMIT = 2_000

/**
 * Finds the next qualified-name segments available at an import directive.
 *
 * Package names come from each index's active [PackageTree][dev.mutwakil.androidide.indexing.api.PackageTree].
 * Declarations are filtered with the same use-site visibility checker as unimported-symbol completion,
 * so private declarations and internal declarations from inaccessible modules are never offered.
 */
context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.importQualifiedNameCandidates(
	directive: KtImportDirective,
): List<ImportQualifiedNameCandidate> {
	abortIfCancelled()

	val fileText = ctx.ktElement.containingKtFile.text
	val placeholderOffset = fileText.indexOf(KT_COMPLETION_PLACEHOLDER)
	if (placeholderOffset < directive.textRange.startOffset) return emptyList()

	val beforeCaret =
		fileText.substring(
			directive.textRange.startOffset,
			minOf(placeholderOffset, directive.textRange.endOffset),
		)
	val importText = beforeCaret.substringAfter("import", missingDelimiterValue = "").trimStart()
	if (importText.isEmpty() && ctx.partial.isNotEmpty()) return emptyList()
	if (" as " in importText || '*' in importText) return emptyList()

	val typedPath = importText.trim()
	val parentPath =
		typedPath
			.removeSuffix(ctx.partial)
			.let { withoutPartial ->
				if (withoutPartial.endsWith('.')) {
					withoutPartial.dropLast(1)
				} else {
					withoutPartial.substringBeforeLast('.', missingDelimiterValue = "")
				}
			}
	val partial = ctx.partial
	val currentPackage =
		ctx.ktElement.containingKtFile.packageDirective
			?.fqName
			?.asString()
	val visibility = env.symbolVisibilityChecker.forUseSite(useSiteModule)
	val indexes = env.unimportedSymbolIndexes
	val candidates = LinkedHashMap<String, ImportQualifiedNameCandidate>()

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

	for (index in indexes) {
		abortIfCancelled()

		for (subpackage in index.subpackages(parentPath, null)) {
			abortIfCancelled()
			val name = subpackage.substringAfterLast('.')
			if (!name.startsWith(partial, ignoreCase = true)) continue
			if (!hasVisibleDeclaration(index, subpackage)) continue

			candidates.putIfAbsent(
				"package:$name",
				ImportQualifiedNameCandidate(name = name, isPackage = true),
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
				ImportQualifiedNameCandidate(name = symbol.shortName, symbol = symbol),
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
				ImportQualifiedNameCandidate(name = symbol.shortName, symbol = symbol),
			)
		}

		if (candidates.size >= IMPORT_CANDIDATE_LIMIT) break
	}

	return candidates.values
		.sortedWith(compareBy<ImportQualifiedNameCandidate> { !it.isPackage }.thenBy { it.name.lowercase() })
		.take(IMPORT_CANDIDATE_LIMIT)
}
