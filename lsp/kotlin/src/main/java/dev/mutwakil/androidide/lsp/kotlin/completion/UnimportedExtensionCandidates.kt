package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.api.indexQuery
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.dedupeKey
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.Name

/**
 * Collects unimported extensions applicable to [receiverType].
 *
 * Unlike [collectUnimportedSymbolMatches], extension lookup is constrained by the receiver type
 * before matching names. This is important for member completion: the receiver expression is
 * explicit, and a top-level extension is not discoverable through the ordinary unimported-symbol
 * name query alone.
 *
 * Names are read as distinct values for each indexed receiver type. This keeps fuzzy and camel-case
 * matching available without fetching every extension row for a receiver on each keystroke. Rows
 * are then fetched by receiver and name, with a bounded overload budget.
 */
internal fun KaSession.collectUnimportedExtensionMatches(
	receiverType: KaType,
	indexes: List<JvmSymbolIndex>,
	partial: String,
	limit: Int,
	fetchBudget: Int,
	nameFilter: (Name) -> Boolean,
	accept: (JvmSymbol) -> Boolean,
): Int {
	if (limit <= 0 || fetchBudget <= 0) return 0

	val receiverNames = receiverTypeIndexNames(receiverType)
	if (receiverNames.isEmpty()) return 0

	val seen = mutableSetOf<String>()
	val rejectedRows = mutableSetOf<Pair<String, String>>()

	fun acceptFirstOccurrence(symbol: JvmSymbol): Boolean {
		val key = symbol.dedupeKey
		if (key in seen) return false

		val row = symbol.sourceId to symbol.key
		if (row in rejectedRows) return false

		if (!accept(symbol)) {
			rejectedRows.add(row)
			return false
		}

		seen.add(key)
		return true
	}

	val exactSources = mutableListOf<() -> Sequence<JvmSymbol>>()
	val prefixSources = mutableListOf<() -> Sequence<JvmSymbol>>()
	for (index in indexes) {
		for (receiverName in receiverNames) {
			abortIfCancelled()
			val names =
				index
					.distinctValues(
						JvmSymbolDescriptor.KEY_NAME,
						indexQuery {
							eq(JvmSymbolDescriptor.KEY_RECEIVER_TYPE, receiverName)
							anyOf(
								JvmSymbolDescriptor.KEY_KIND,
								listOf(
									JvmSymbolKind.EXTENSION_FUNCTION.name,
									JvmSymbolKind.EXTENSION_PROPERTY.name,
								),
							)
							this.limit = 0
						},
					).filter(Name::isValidIdentifier)
					.filter {
						abortIfCancelled()
						nameFilter(Name.identifier(it))
					}.distinct()
					.sortedWith(
						compareBy<String> { !it.equals(partial, ignoreCase = true) }
							.thenBy { it.lowercase() },
					)

			for (name in names) {
				val source = {
					abortIfCancelled()
					index
						.findExtensionsFor(
							receiverTypeFqName = receiverName,
							namePrefix = name,
							limit = fetchBudget,
						).filter { symbol ->
							symbol.shortName == name && symbol.isExtension
						}
				}
				if (name.equals(partial, ignoreCase = true)) {
					exactSources.add(source)
				} else {
					prefixSources.add(source)
				}
			}
		}
	}

	return collectUpToLimit(
		limit = limit,
		sources = exactSources + prefixSources,
		accept = ::acceptFirstOccurrence,
	)
}

private fun KaSession.receiverTypeIndexNames(receiverType: KaType): Set<String> =
	(sequenceOf(receiverType) + receiverType.allSupertypes)
		.mapNotNull { type ->
			val lowerBound = if (type is KaFlexibleType) type.lowerBound else type
			(lowerBound as? KaClassType)?.classId
		}.flatMapTo(LinkedHashSet(), ::extensionIndexReceiverNames)
