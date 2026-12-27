package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.jvm.JvmClassInfo
import dev.mutwakil.androidide.indexing.jvm.JvmFieldInfo
import dev.mutwakil.androidide.indexing.jvm.JvmFunctionInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

internal data class ImportCandidate(
	val name: String,
	val symbol: JvmSymbol? = null,
	val isPackage: Boolean = false,
	val isQuoted: Boolean = false,
	val matchPrefix: String? = null,
)

internal data class ImportPathAtCaret(
	val parentPath: String,
	val currentSegment: String,
)

/**
 * Resolves the package qualifier and current segment from the PSI path containing the placeholder.
 */
internal fun List<String>.importPathAtPlaceholder(): ImportPathAtCaret? {
	val currentIndex = indexOfFirst { it.contains(KT_COMPLETION_PLACEHOLDER) }
	if (currentIndex < 0) return null

	return ImportPathAtCaret(
		parentPath = take(currentIndex).joinToString("."),
		currentSegment = this[currentIndex],
	)
}

/**
 * Returns the start of the import-name token at [column].
 *
 * Backtick-quoted Kotlin identifiers may contain whitespace and punctuation, so their delimiters
 * define the token boundary instead of ordinary identifier characters.
 */
private data class ImportSegmentBoundary(
	val start: Int,
	val openingBacktick: Int?,
)

private fun importSegmentBoundary(
	line: CharSequence,
	caret: Int,
): ImportSegmentBoundary {
	var start = 0
	var openingBacktick: Int? = null
	var blockCommentDepth = 0
	var inLineComment = false
	var index = 0

	while (index < caret) {
		val current = line[index]
		val next = line.getOrNull(index + 1)
		when {
			inLineComment -> {
				break
			}

			blockCommentDepth > 0 -> {
				when {
					current == '/' && next == '*' -> {
						blockCommentDepth++
						index++
					}

					current == '*' && next == '/' -> {
						blockCommentDepth--
						index++
					}
				}
			}

			openingBacktick != null -> {
				if (current == '`') openingBacktick = null
			}

			current == '/' && next == '/' -> {
				inLineComment = true
			}

			current == '/' && next == '*' -> {
				blockCommentDepth = 1
				index++
			}

			current == '`' -> {
				openingBacktick = index
			}

			current == '.' -> {
				start = index + 1
			}
		}
		index++
	}
	return ImportSegmentBoundary(start, openingBacktick)
}

/**
 * Returns the start of the import-name token at [column].
 *
 * Backtick-quoted Kotlin identifiers may contain whitespace and punctuation, so their delimiters
 * define the token boundary instead of ordinary identifier characters.
 */
internal fun importIdentifierStart(
	line: CharSequence,
	column: Int,
): Int {
	val caret = column.coerceIn(0, line.length)
	val boundary = importSegmentBoundary(line, caret)
	boundary.openingBacktick?.let { return it }

	var start = caret
	while (start > boundary.start && Character.isJavaIdentifierPart(line[start - 1])) start--
	return start
}

/**
 * Returns the end of the import-name token at [column], excluding comments and the next qualifier.
 */
internal fun importIdentifierEnd(
	line: CharSequence,
	column: Int,
): Int {
	val caret = column.coerceIn(0, line.length)
	val boundary = importSegmentBoundary(line, caret)
	if (boundary.openingBacktick != null) {
		val closingBacktick = (caret until line.length).firstOrNull { line[it] == '`' }
		return closingBacktick?.plus(1) ?: line.length
	}

	var end = caret
	while (end < line.length && Character.isJavaIdentifierPart(line[end])) end++
	return end
}

internal fun ImportPathAtCaret.importPrefixAtCaret(): String = currentSegment.substringBefore(KT_COMPLETION_PLACEHOLDER).removePrefix("`")

internal fun importEditHandler(inImportDirective: Boolean): BaseKotlinEditHandler =
	if (inImportDirective) ImportCompletionEditHandler() else BaseKotlinEditHandler()

private class ImportCompletionEditHandler : BaseKotlinEditHandler() {
	override fun getIdentifierStart(
		text: CharSequence,
		end: Int,
	): Int = importIdentifierStart(text, end)

	override fun performEditsInternal(
		item: CompletionItem,
		editor: CodeEditor,
		text: Content,
		line: Int,
		column: Int,
		index: Int,
	) {
		val end = importIdentifierEnd(text.getLine(line), column)
		if (end > column) text.delete(line, column, line, end)
		super.performEditsInternal(item, editor, text, line, column, index)
	}
}

context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.collectImportCompletions(
	directive: KtImportDirective,
	to: MutableList<CompletionItem>,
) {
	for (candidate in importCandidates(directive)) {
		abortIfCancelled()
		to += importCandidateToCompletionItem(candidate, inImportDirective = true) ?: continue
	}
}

/**
 * @param inImportDirective only there may the whole token around the cursor be replaced: in code, a
 *   backtick or a quote on the line need not have anything to do with the name.
 */
context(ctx: AnalysisContext)
internal fun KaSession.importCandidateToCompletionItem(
	candidate: ImportCandidate,
	inImportDirective: Boolean,
): CompletionItem? {
	val symbol = candidate.symbol
	if (!candidate.isPackage && symbol == null) return null

	val item =
		KotlinCompletionItem(editHandler = importEditHandler(inImportDirective)).apply {
			ideLabel = candidate.name
			insertText = candidate.name.toKotlinIdentifier(preserveBackticks = candidate.isQuoted)
			completionKind =
				if (candidate.isPackage) {
					CompletionItemKind.MODULE
				} else {
					symbol!!.toCompletionItemKind()
				}
			matchLevel =
				memoizedMatchLevel(
					ctx.matchLevelCache,
					candidate.name,
					candidate.matchPrefix ?: ctx.partial,
				)
			ideSortText = "0${candidate.name}"
		}
	if (symbol != null) item.detail = symbol.fqName
	return item
}

private val KOTLIN_KEYWORDS =
	setOf(
		"as",
		"break",
		"class",
		"continue",
		"do",
		"else",
		"false",
		"for",
		"fun",
		"if",
		"in",
		"interface",
		"is",
		"null",
		"object",
		"package",
		"return",
		"super",
		"this",
		"throw",
		"true",
		"try",
		"typealias",
		"typeof",
		"val",
		"var",
		"when",
		"while",
		"by",
		"catch",
		"constructor",
		"delegate",
		"dynamic",
		"field",
		"file",
		"finally",
		"get",
		"import",
		"init",
		"param",
		"property",
		"receiver",
		"set",
		"setparam",
		"where",
		"actual",
		"abstract",
		"annotation",
		"companion",
		"const",
		"crossinline",
		"data",
		"enum",
		"expect",
		"external",
		"final",
		"infix",
		"inline",
		"inner",
		"internal",
		"lateinit",
		"noinline",
		"open",
		"operator",
		"out",
		"override",
		"private",
		"protected",
		"public",
		"reified",
		"sealed",
		"suspend",
		"tailrec",
		"vararg",
		"value",
	)

/** Escapes names that Kotlin cannot use as unquoted identifiers for import insertion. */
private fun String.toKotlinIdentifier(preserveBackticks: Boolean = false): String {
	val validIdentifier =
		isNotEmpty() &&
			Character.isJavaIdentifierStart(first()) &&
			all { Character.isJavaIdentifierPart(it) && it.code != 36 }
	if (preserveBackticks || !validIdentifier || this in KOTLIN_KEYWORDS) {
		return if (none { it.code == 96 || it == '\n' || it == '\r' }) 96.toChar() + this + 96.toChar() else this
	}
	return this
}

private fun JvmSymbol.toCompletionItemKind(): CompletionItemKind =
	when (kind) {
		JvmSymbolKind.CLASS,
		JvmSymbolKind.OBJECT,
		JvmSymbolKind.COMPANION_OBJECT,
		JvmSymbolKind.DATA_CLASS,
		JvmSymbolKind.VALUE_CLASS,
		JvmSymbolKind.SEALED_CLASS,
		JvmSymbolKind.TYPE_ALIAS,
		-> CompletionItemKind.CLASS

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

/**
 * Finds the next package or declaration segment for an import directive.
 *
 * The import path is read from Kotlin PSI rather than reparsing directive text. The PSI name at the
 * caret contains the completion placeholder; [AnalysisContext.partial] supplies the text before it.
 */
context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.importCandidates(directive: KtImportDirective): List<ImportCandidate> {
	abortIfCancelled()

	val reference = directive.importedReference ?: return emptyList()
	val pathAtCaret = reference.importPathSegments().importPathAtPlaceholder() ?: return emptyList()
	val preserveBackticks =
		reference.text
			.substringAfterLast('.')
			.trimStart()
			.startsWith(96.toChar())

	return qualifiedCandidates(pathAtCaret.parentPath, pathAtCaret.importPrefixAtCaret(), preserveBackticks)
}

/**
 * The packages and declarations below [parentPath] whose names start with [partial]: what a
 * qualified name can continue with, in an import or in code.
 */
context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.qualifiedCandidates(
	parentPath: String,
	partial: String,
	preserveBackticks: Boolean = false,
): List<ImportCandidate> {
	val currentPackage =
		ctx.ktElement.containingKtFile.packageDirective
			?.fqName
			?.asString()
	val visibility = env.symbolVisibilityChecker.forUseSite(useSiteModule)
	val indexes = env.unimportedSymbolIndexes
	val candidates = LinkedHashMap<String, ImportCandidate>()

	// Keep package candidates only when an active index can reach a visible declaration below them.
	val packageNames = LinkedHashSet<String>()
	for (index in indexes) {
		if (packageNames.size >= UNIMPORTED_SYMBOL_FETCH_BUDGET) break
		abortIfCancelled()
		index
			.findImportSubpackages(
				parentPackage = parentPath,
				namePrefix = partial,
				limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
			).filterNot { it in packageNames }
			.take(UNIMPORTED_SYMBOL_FETCH_BUDGET - packageNames.size)
			.forEach(packageNames::add)
	}

	val javaSources = JavaSourceClasses.visibleFrom(env, ctx.file)
	val visiblePackages = mutableSetOf<String>()
	for (index in indexes) {
		val pending = ArrayDeque<Pair<String, String>>()
		for (candidate in packageNames) {
			// A package may contain only top-level callables and be absent from the class package tree.
			pending.addLast(candidate to candidate)
		}
		var scannedPackages = 0
		while (pending.isNotEmpty() && scannedPackages < UNIMPORTED_SYMBOL_FETCH_BUDGET) {
			abortIfCancelled()
			val (packageName, candidateRoot) = pending.removeFirst()
			scannedPackages++

			val classifierResults =
				index
					.findImportClassifiersInPackage(
						packageName = packageName,
						limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
					).toList()
			val classifiers = classifierResults
			val hasVisibleClassifier =
				classifiers.any {
					abortIfCancelled()
					visibility.isVisible(it, useSitePackage = currentPackage)
				}
			val classifierSearchIncomplete =
				!hasVisibleClassifier && classifierResults.size >= UNIMPORTED_SYMBOL_FETCH_BUDGET
			val callables =
				if (hasVisibleClassifier || classifierSearchIncomplete) {
					emptyList()
				} else {
					index
						.findImportTopLevelCallablesInPackage(
							packageName = packageName,
							limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
						).toList()
				}
			val hasVisibleCallable =
				callables.any {
					abortIfCancelled()
					visibility.isVisible(it, useSitePackage = currentPackage)
				}
			val callableSearchIncomplete =
				!hasVisibleCallable && callables.size >= UNIMPORTED_SYMBOL_FETCH_BUDGET

			if (hasVisibleClassifier || hasVisibleCallable ||
				classifierSearchIncomplete || callableSearchIncomplete
			) {
				// A full page of inaccessible declarations is inconclusive, not proof of invisibility.
				visiblePackages += candidateRoot
				continue
			}

			val remainingPackageBudget = UNIMPORTED_SYMBOL_FETCH_BUDGET - scannedPackages
			if (remainingPackageBudget <= 0) {
				// No budget remains to establish whether this package has descendants.
				visiblePackages += candidateRoot
				continue
			}
			index
				.findImportSubpackages(
					parentPackage = packageName,
					limit = remainingPackageBudget,
				).forEach { child -> pending.addLast(child to candidateRoot) }
		}
		// The traversal is bounded. Keep roots whose descendants remain queued rather than
		// treating an unfinished search as evidence that those packages are unreachable.
		pending.forEach { (_, candidateRoot) -> visiblePackages += candidateRoot }
	}

	(
		packageNames.filter { it in visiblePackages }.map {
			it.substringAfterLast(
				'.',
			)
		} +
			javaSources
				?.subpackages(parentPath, partial) { visibility.isVisible(it, useSitePackage = currentPackage) }
				.orEmpty()
	).distinct()
		.sorted()
		.take(UNIMPORTED_SYMBOL_DISPLAY_LIMIT)
		.forEach { name ->
			candidates.putIfAbsent(
				"package:$name",
				ImportCandidate(name = name, isPackage = true, isQuoted = preserveBackticks, matchPrefix = partial),
			)
		}

	val seenSymbols = mutableSetOf<String>()

	fun acceptSymbol(symbol: JvmSymbol): Boolean {
		abortIfCancelled()
		if (!visibility.isVisible(symbol, useSitePackage = currentPackage)) return false
		if (!seenSymbols.add(symbol.fqName)) return false
		candidates.putIfAbsent(
			"symbol:${symbol.fqName}",
			ImportCandidate(
				name = symbol.shortName,
				symbol = symbol,
				isQuoted = preserveBackticks,
				matchPrefix = partial,
			),
		)
		return true
	}

	val remaining = UNIMPORTED_SYMBOL_DISPLAY_LIMIT - candidates.size
	if (remaining > 0) {
		val sources =
			buildList<() -> Sequence<JvmSymbol>> {
				if (javaSources != null) add { javaSources.inPackage(parentPath, partial) }
				for (index in indexes) {
					add {
						abortIfCancelled()
						index.findImportClassifiersInPackage(
							packageName = parentPath,
							namePrefix = partial,
							limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
						)
					}
					add {
						abortIfCancelled()
						index.findImportTopLevelCallablesInPackage(
							packageName = parentPath,
							namePrefix = partial,
							limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
						)
					}
					add {
						abortIfCancelled()
						val segments = parentPath.split('.')
						val packageSegmentCount =
							(segments.size downTo 1).firstOrNull { count ->
								index.containsPackage(segments.take(count).joinToString("."), null)
							} ?: 0
						val packageName = segments.take(packageSegmentCount).joinToString(".")
						val classSegments = segments.drop(packageSegmentCount)
						if (classSegments.isEmpty()) {
							emptySequence()
						} else {
							val containingClassName =
								classSegments.dropLast(1).takeIf { it.isNotEmpty() }?.let { parents ->
									val packageInternalName = packageName.replace('.', '/')
									val nestedName = parents.joinToString("$")
									if (packageInternalName.isEmpty()) nestedName else "$packageInternalName/$nestedName"
								}
							val owners =
								index
									.findImportOwner(
										packageName = packageName,
										simpleName = classSegments.last(),
										containingClassName = containingClassName.orEmpty(),
										limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
									).filter { owner ->
										visibility.isVisible(owner, useSitePackage = currentPackage)
									}
							owners.flatMap { owner ->
								abortIfCancelled()
								val internalName = (owner.data as? JvmClassInfo)?.internalName
								if (internalName.isNullOrEmpty()) {
									emptySequence()
								} else {
									index
										.findImportMembersOf(
											classFqName = internalName,
											namePrefix = partial,
											limit = UNIMPORTED_SYMBOL_FETCH_BUDGET,
											includeEnumEntries = owner.kind == JvmSymbolKind.ENUM,
											includeKotlinMembers =
												owner.kind == JvmSymbolKind.OBJECT ||
													owner.kind == JvmSymbolKind.COMPANION_OBJECT,
										).filter { it.isImportableMemberOf(owner) }
								}
							}
						}
					}
				}
			}

		collectUpToLimit(limit = remaining, sources = sources, accept = ::acceptSymbol)
	}

	return candidates.values
		.sortedWith(compareBy<ImportCandidate> { !it.isPackage }.thenBy { it.name.lowercase() })
		.take(UNIMPORTED_SYMBOL_DISPLAY_LIMIT)
}

private fun JvmSymbol.isImportableMemberOf(owner: JvmSymbol): Boolean {
	if (kind == JvmSymbolKind.ENUM_ENTRY) return owner.kind == JvmSymbolKind.ENUM
	if (kind.isClassifier) return true
	return when (language) {
		JvmSourceLanguage.JAVA -> {
			when (val memberData = data) {
				is JvmFunctionInfo -> memberData.isStatic
				is JvmFieldInfo -> memberData.isStatic
				else -> kind == JvmSymbolKind.ENUM_ENTRY
			}
		}

		JvmSourceLanguage.KOTLIN -> {
			owner.kind == JvmSymbolKind.OBJECT || owner.kind == JvmSymbolKind.COMPANION_OBJECT
		}
	}
}

/** Returns the import's qualified-name components directly from its PSI expression tree. */
internal fun KtExpression.importPathSegments(): List<String> =
	when (this) {
		is KtDotQualifiedExpression -> {
			receiverExpression.importPathSegments() + selectorExpression?.importPathSegments().orEmpty()
		}

		is KtNameReferenceExpression -> {
			listOf(getReferencedName())
		}

		else -> {
			emptyList()
		}
	}

/** What a place in code, unlike an import, can use a qualified name for. */
internal enum class QualifiedNameUse { EXPRESSION, TYPE }

/**
 * Adds what continues the package name [packageName] written in code. The names are inserted as they
 * are: the code already qualifies them, so nothing is imported.
 */
context(env: AbstractCompilationEnvironment, ctx: AnalysisContext)
internal fun KaSession.collectQualifiedNameCompletions(
	packageName: String,
	use: QualifiedNameUse,
	to: MutableList<CompletionItem>,
) {
	for (candidate in qualifiedCandidates(packageName, ctx.partial)) {
		abortIfCancelled()
		val kind = candidate.symbol?.kind
		if (use == QualifiedNameUse.TYPE && kind != null && !kind.isClassifier) continue
		to += importCandidateToCompletionItem(candidate, inImportDirective = false) ?: continue
	}
}
