package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.api.indexQuery
import dev.mutwakil.androidide.indexing.jvm.JvmFieldInfo
import dev.mutwakil.androidide.indexing.jvm.JvmFunctionInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.dedupeKey
import org.jetbrains.kotlin.name.Name

/** Names asked for in one query, well below SQLite's limit on bound values. */
private const val NAMES_PER_QUERY = 50

/**
 * The names of the extensions that [indexes] hold for the receivers in [receiverTypeNames].
 *
 * Read once per request and used twice: to look the names up in the file's scopes, and to fetch the
 * ones no scope has. Unfiltered by the typed prefix, since completion also accepts camel-case and
 * fuzzy matches, and unlimited, since a capped name list silently loses candidates.
 */
internal class IndexedExtensions(
	indexes: List<JvmSymbolIndex>,
	receiverTypeNames: Set<String>,
) {
	private class Receiver(
		val index: JvmSymbolIndex,
		val typeName: String,
		val names: List<String>,
	)

	// In the order of the indexes, then of the receivers: a type's own extensions before its supertypes'.
	private val receivers =
		indexes.flatMap { index ->
			receiverTypeNames.mapNotNull { typeName ->
				abortIfCancelled()
				val query =
					indexQuery {
						eq(JvmSymbolDescriptor.KEY_RECEIVER_TYPE, typeName)
						limit = 0
					}
				val names = index.distinctValues(JvmSymbolDescriptor.KEY_NAME, query).filter(Name::isValidIdentifier).toList()
				if (names.isEmpty()) null else Receiver(index, typeName, names)
			}
		}

	val names: Set<Name> = receivers.flatMapTo(LinkedHashSet()) { receiver -> receiver.names.map(Name::identifier) }

	/**
	 * Hands the extensions whose names pass [nameFilter] to [accept], those named [partial] first, until
	 * it has taken [limit] of them. Returns how many it took.
	 *
	 * Rows are fetched for many names at a time. One query per name made completing right after a dot,
	 * where every name passes, run hundreds of them.
	 */
	fun collect(
		partial: String,
		limit: Int,
		nameFilter: (Name) -> Boolean,
		accept: (JvmSymbol) -> Boolean,
	): Int {
		val taken = HashSet<String>()

		fun sources(isExact: Boolean): List<() -> Sequence<JvmSymbol>> =
			receivers.flatMap { receiver ->
				receiver.names
					.filter { it.equals(partial, ignoreCase = true) == isExact && nameFilter(Name.identifier(it)) }
					.sortedBy { it.lowercase() }
					.chunked(NAMES_PER_QUERY)
					.map { names ->
						{
							abortIfCancelled()
							receiver.index
								.findExtensionsNamed(receiver.typeName, names)
								.filter { it.isExtension }
						}
					}
			}

		return collectUpToLimit(limit, sources(isExact = true) + sources(isExact = false)) { symbol ->
			symbol.dedupeKey !in taken && accept(symbol).also { if (it) taken += symbol.dedupeKey }
		}
	}
}

/** Whether this extension is declared on a nullable type, such as `String?`. */
internal val JvmSymbol.hasNullableReceiver: Boolean
	get() =
		when (val info = data) {
			is JvmFunctionInfo -> info.kotlin?.receiverTypeDisplayName
			is JvmFieldInfo -> info.kotlin?.receiverTypeDisplayName
			else -> null
		}.orEmpty().endsWith("?")
