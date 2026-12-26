package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.api.describeSnippet
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import dev.mutwakil.androidide.lsp.kotlin.utils.wrapLongStub
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.InsertTextFormat
import dev.mutwakil.androidide.lsp.models.MatchLevel
import dev.mutwakil.androidide.preferences.utils.indentationUnit
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.components.directlyOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.components.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.renderer.types.KaTypeRenderer
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.types.renderers.KaFlexibleTypeRenderer
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.utils.printer.PrettyPrinter
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.slf4j.LoggerFactory

/**
 * Prints types as source. A Java type has unknown nullability at every level, which is printed as
 * `List<String!>!` and is not Kotlin; its non-null bound is, and may override it.
 */
@OptIn(KaExperimentalApi::class)
private val SOURCE_TYPE_RENDERER: KaTypeRenderer =
	KaTypeRendererForSource.WITH_QUALIFIED_NAMES.with {
		flexibleTypeRenderer =
			object : KaFlexibleTypeRenderer {
				override fun renderType(
					analysisSession: KaSession,
					type: KaFlexibleType,
					typeRenderer: KaTypeRenderer,
					printer: PrettyPrinter,
				) = typeRenderer.renderType(analysisSession, type.lowerBound, printer)
			}
	}

private val WHITESPACE = Regex("\\s+")

private const val STUB_BODY = "TODO(\"Not yet implemented\")"

private val logger = LoggerFactory.getLogger("OverrideCompletionProvider")

private val QUALIFIED_TYPE =
	Regex(
		"""(?<![A-Za-z0-9_`])((?:[A-Za-z_][A-Za-z0-9_]*\.)+[A-Z][A-Za-z0-9_]*(?:\.[A-Z][A-Za-z0-9_]*)*)""",
	)

internal data class RenderedOverrideStub(
	val text: String,
	val imports: Set<String>,
)

/**
 * Adds inherited overridable members to scope completion when the cursor is in a class/object body.
 *
 * Same-name ordinary scope items are replaced so selecting an inherited member inserts a complete
 * override declaration instead of a call expression.
 */
@OptIn(KaExperimentalApi::class)
context(ctx: AnalysisContext)
internal fun KaSession.collectOverrideCompletions(to: MutableList<CompletionItem>) {
	val isInBody = ctx.declarationContext == DeclarationContext.CLASS_BODY || ctx.declarationContext == DeclarationContext.OBJECT_BODY
	if (!isInBody || ctx.partial.isBlank()) return

	val offset = ctx.psiElement.textRange.startOffset
	val classOrObject = ctx.psiElement.getParentOfType<KtClassOrObject>(strict = false) ?: return
	if (classOrObject.body?.textRange?.contains(offset) != true) return

	val function =
		ctx.psiElement
			.getParentOfType<KtNamedFunction>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val property =
		ctx.psiElement
			.getParentOfType<KtProperty>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val isFunctionName = function?.nameIdentifier?.textRange?.contains(offset) == true
	val isPropertyName = property?.nameIdentifier?.textRange?.contains(offset) == true
	val currentModifiers =
		(function?.modifierList?.text.orEmpty() + " " + property?.modifierList?.text.orEmpty())
			.split(WHITESPACE)
			.filter(String::isNotBlank)
			.toSet()

	// Inside a body or an initializer, where a declaration cannot start.
	if ((function != null && !isFunctionName) || (property != null && !isPropertyName)) return
	// A signature that is already written would end up after the inserted one.
	if (isFunctionName && function?.valueParameterList != null) return
	if (isPropertyName && property != null &&
		(property.typeReference != null || property.initializer != null || property.delegateExpression != null)
	) {
		return
	}
	if ((isFunctionName || isPropertyName) && "override" !in currentModifiers) return

	val classSymbol = classOrObject.symbol as? KaClassSymbol ?: return
	val members =
		overridableMembers(classSymbol, ctx.ktFile.packageFqName) { name ->
			memoizedMatchLevel(ctx.matchLevelCache, name.asString(), ctx.partial) != MatchLevel.NO_MATCH
		}
	if (members.isEmpty()) return

	val unit = detectIndentUnit(ctx.ktFile.text, indentationUnit())
	val typeNames = FileTypeNames(ctx.ktFile, classOrObject)
	val items = mutableListOf<CompletionItem>()
	val labels = mutableSetOf<String>()
	for (member in members) {
		abortIfCancelled()
		val name = member.name?.asString() ?: continue
		if (isFunctionName && member !is KaNamedFunctionSymbol) continue
		if (isPropertyName && member !is KaPropertySymbol) continue

		val omitDeclarationPrefix =
			(isFunctionName && member is KaNamedFunctionSymbol) ||
				(isPropertyName && member is KaPropertySymbol)
		val hasExistingTypeParameters =
			function?.takeIf { isFunctionName }?.typeParameterList != null
		if (hasExistingTypeParameters && member is KaNamedFunctionSymbol && member.typeParameters.isNotEmpty()) continue
		if (isPropertyName && property?.isVar == false && member is KaPropertySymbol && !member.isVal) continue
		if (isFunctionName && member is KaNamedFunctionSymbol &&
			(member.isSuspend != ("suspend" in currentModifiers) || member.isInfix != ("infix" in currentModifiers))
		) {
			continue
		}

		val rendered =
			try {
				renderOverrideCompletionStub(
					member = member,
					typeNames = typeNames,
					// The editor starts every line of a snippet with the indentation of the line it is typed on.
					indent = "",
					unit = unit,
					includeDeclarationPrefix = !omitDeclarationPrefix,
					existingTypeParameters = hasExistingTypeParameters,
					existingPropertyIsVar = property?.takeIf { isPropertyName }?.isVar == true,
				)
			} catch (error: Throwable) {
				if (error.isCancellation()) throw error
				// One member that cannot be written must not cost the others.
				logger.warn("Cannot write an override of {}", name, error)
				null
			} ?: continue

		val item = KotlinCompletionItem()
		item.ideLabel = name
		item.matchLevel = memoizedMatchLevel(ctx.matchLevelCache, name, ctx.partial)
		item.completionKind =
			if (member is KaPropertySymbol) CompletionItemKind.PROPERTY else CompletionItemKind.METHOD
		item.detail =
			when (member) {
				is KaNamedFunctionSymbol -> {
					val parameters =
						member.valueParameters.joinToString(", ") {
							"${it.name.asString()}: ${renderType(it.returnType)}"
						}
					"override fun $name($parameters)"
				}

				is KaPropertySymbol -> {
					"override ${if (member.isVal) "val" else "var"} $name: ${renderType(member.returnType)}"
				}

				else -> {
					name
				}
			}
		item.insertTextFormat = InsertTextFormat.SNIPPET
		item.insertText = escapeSnippetText(rendered.text)
		item.snippetDescription = describeSnippet(prefix = ctx.partial)
		item.additionalEditHandler = OverrideCompletionEditHandler(ctx, rendered.imports)
		items += item
		labels += name
	}

	to.removeAll { item ->
		item.ideLabel in labels &&
			(
				item.completionKind == CompletionItemKind.METHOD ||
					item.completionKind == CompletionItemKind.FUNCTION ||
					item.completionKind == CompletionItemKind.PROPERTY ||
					item.completionKind == CompletionItemKind.FIELD
			)
	}
	to.addAll(0, items)
}

/**
 * The inherited functions and properties [classSymbol] can still override, whose names pass
 * [nameFilter]. [filePackage] is the package of the class's file: a local class or an anonymous object
 * has no class id to read it from.
 *
 * The scope is asked by name rather than filtered afterwards: in an Android class it holds the members
 * of the whole framework hierarchy, and every one it returns is materialized.
 */
@OptIn(KaExperimentalApi::class)
internal fun KaSession.overridableMembers(
	classSymbol: KaClassSymbol,
	filePackage: FqName,
	nameFilter: (Name) -> Boolean = { true },
): List<KaCallableSymbol> =
	classSymbol.memberScope
		.callables(nameFilter)
		.filter { member ->
			abortIfCancelled()
			(member is KaNamedFunctionSymbol || member is KaPropertySymbol) &&
				!member.isExtension &&
				member.modality != KaSymbolModality.FINAL &&
				member.origin != KaSymbolOrigin.DELEGATED &&
				isDeclaredOutside(member, classSymbol, filePackage)
		}.sortedBy { it.name?.asString().orEmpty() }
		.toList()

/** Whether [classSymbol] inherits [member] from a class that lets it be overridden there. */
@OptIn(KaExperimentalApi::class)
private fun KaSession.isDeclaredOutside(
	member: KaCallableSymbol,
	classSymbol: KaClassSymbol,
	filePackage: FqName,
): Boolean {
	val owner = member.fakeOverrideOriginal.containingSymbol
	if (owner == classSymbol) return false
	return member.visibility != KaSymbolVisibility.PACKAGE_PRIVATE ||
		(owner as? KaClassSymbol)?.classId?.packageFqName == filePackage
}

@OptIn(KaExperimentalApi::class)
internal fun KaSession.renderOverrideCompletionStub(
	member: KaCallableSymbol,
	typeNames: FileTypeNames,
	indent: String,
	unit: String,
	includeDeclarationPrefix: Boolean = true,
	existingTypeParameters: Boolean = false,
	existingPropertyIsVar: Boolean = false,
): RenderedOverrideStub? {
	val text =
		when (member) {
			is KaNamedFunctionSymbol -> renderFunction(member, indent, unit, includeDeclarationPrefix, existingTypeParameters)
			is KaPropertySymbol -> renderProperty(member, indent, unit, includeDeclarationPrefix, existingPropertyIsVar)
			else -> return null
		}
	val typeParameterNames = (member as? KaNamedFunctionSymbol)?.typeParameters?.map { it.name.asString() }.orEmpty()
	val shortened = shortenQualifiedTypes(text, typeNames, typeParameterNames)
	// What the user has typed already, so the formatter sees a whole declaration.
	val typedPrefix =
		when {
			includeDeclarationPrefix -> ""
			member is KaPropertySymbol -> if (member.isVal && !existingPropertyIsVar) "override val " else "override var "
			else -> "override fun "
		}
	return RenderedOverrideStub(
		wrapLongStub(shortened.text, indent, unit, typedPrefix, SNIPPET_TAB_STOP),
		shortened.imports,
	)
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderFunction(
	fn: KaNamedFunctionSymbol,
	indent: String,
	unit: String,
	includeDeclarationPrefix: Boolean,
	existingTypeParameters: Boolean,
): String {
	val modifiers =
		buildString {
			if (includeDeclarationPrefix) {
				append(visibilityPrefix(fn.visibility))
				append("override ")
				if (fn.isSuspend) append("suspend ")
				if (fn.isOperator) append("operator ")
				if (fn.isInfix) append("infix ")
				append("fun ")
			}
		}
	val typeParameters = if (existingTypeParameters) "" else renderTypeParameters(fn.typeParameters)
	val parameters =
		fn.valueParameters.joinToString(", ") { parameter ->
			val name = renderIdentifier(parameter.name.asString())
			val vararg = if (parameter.isVararg) "vararg " else ""
			"$vararg$name: ${renderType(parameter.returnType)}"
		}
	val returnType = if (fn.returnType.isUnitType) "" else ": ${renderType(fn.returnType)}"
	val whereClause = if (existingTypeParameters) "" else renderWhereClause(fn.typeParameters)
	var hasSeenVararg = false
	val callArguments =
		fn.valueParameters.joinToString(", ") { parameter ->
			val name = renderIdentifier(parameter.name.asString())
			val argument =
				when {
					parameter.isVararg -> "*$name"
					hasSeenVararg -> "$name = $name"
					else -> name
				}
			if (parameter.isVararg) hasSeenVararg = true
			argument
		}
	val typeArguments =
		fn.typeParameters
			.takeIf { it.isNotEmpty() }
			?.joinToString(", ", "<", ">") {
				renderIdentifier(it.name.asString())
			}.orEmpty()
	val superCall =
		concreteClassSuperMember(fn)?.let {
			"super.${renderIdentifier(fn.name.asString())}$typeArguments($callArguments)"
		}
	val body = superCall ?: STUB_BODY
	val expression = if (superCall != null && !fn.returnType.isUnitType) "return $body" else body

	return buildString {
		append(modifiers)
		if (typeParameters.isNotEmpty()) append(typeParameters).append(" ")
		append(renderIdentifier(fn.name.asString())).append("(").append(parameters).append(")")
		append(returnType).append(whereClause).append(" {\n")
		append(indent)
			.append(unit)
			.append(expression)
			.append(SNIPPET_TAB_STOP)
			.append("\n")
		append(indent).append("}")
	}
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderProperty(
	property: KaPropertySymbol,
	indent: String,
	unit: String,
	includeDeclarationPrefix: Boolean,
	existingPropertyIsVar: Boolean,
): String {
	val prefix =
		if (includeDeclarationPrefix) visibilityPrefix(property.visibility) + "override " else ""
	val keyword =
		if (includeDeclarationPrefix) {
			if (property.isVal) "val " else "var "
		} else {
			""
		}
	val name = property.name?.asString() ?: return ""
	val superProperty = concreteClassSuperMember(property) as? KaPropertySymbol
	val renderedName = renderIdentifier(name)
	val getter = superProperty?.let { "super.$renderedName" } ?: STUB_BODY
	val superSetter = superProperty?.setter
	val setter =
		if (superProperty != null && !superProperty.isVal &&
			superSetter != null && superSetter.visibility != KaSymbolVisibility.PRIVATE
		) {
			"super.$renderedName = value"
		} else {
			STUB_BODY
		}

	return buildString {
		append(prefix)
			.append(keyword)
			.append(renderedName)
			.append(": ")
			.append(renderType(property.returnType))
			.append("\n")
		append(indent)
			.append(unit)
			.append("get() = ")
			.append(getter)
			.append(SNIPPET_TAB_STOP)
		if (!property.isVal || existingPropertyIsVar) {
			append("\n")
				.append(indent)
				.append(unit)
				.append("set(value) { ")
				.append(setter)
				.append(" }")
		}
	}
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.concreteClassSuperMember(member: KaCallableSymbol): KaCallableSymbol? {
	val directlyOverridden = member.directlyOverriddenSymbols.toList()
	// Class member scopes expose inherited declarations as fake overrides. Those symbols can
	// have no directlyOverriddenSymbols even though fakeOverrideOriginal identifies the concrete
	// declaration that supplies the inherited implementation.
	val candidates =
		if (directlyOverridden.isNotEmpty()) {
			directlyOverridden
		} else {
			listOf(member.fakeOverrideOriginal)
		}
	return candidates
		.distinct()
		.filter { candidate ->
			candidate.modality != KaSymbolModality.ABSTRACT &&
				(candidate.containingSymbol as? KaClassSymbol)?.classKind == KaClassKind.CLASS
		}.singleOrNull()
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderTypeParameters(parameters: List<KaTypeParameterSymbol>): String {
	if (parameters.isEmpty()) return ""
	return parameters.joinToString(", ", "<", ">") { parameter ->
		val bounds = parameter.upperBounds.map { renderType(it) }.filterNot { it == "kotlin.Any?" || it == "Any?" }
		if (bounds.size ==
			1
		) {
			"${renderIdentifier(parameter.name.asString())} : ${bounds.single()}"
		} else {
			renderIdentifier(parameter.name.asString())
		}
	}
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderWhereClause(parameters: List<KaTypeParameterSymbol>): String {
	val bounds =
		parameters.flatMap { parameter ->
			val meaningful = parameter.upperBounds.map { renderType(it) }.filterNot { it == "kotlin.Any?" || it == "Any?" }
			if (meaningful.size > 1) meaningful.map { "${renderIdentifier(parameter.name.asString())} : $it" } else emptyList()
		}
	return if (bounds.isEmpty()) "" else " where ${bounds.joinToString(", ")}"
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderType(type: org.jetbrains.kotlin.analysis.api.types.KaType): String = renderName(type, SOURCE_TYPE_RENDERER)

private fun visibilityPrefix(visibility: KaSymbolVisibility): String =
	when (visibility) {
		KaSymbolVisibility.PROTECTED -> "protected "
		KaSymbolVisibility.INTERNAL -> "internal "
		else -> ""
	}

private val KOTLIN_HARD_KEYWORDS =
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
	)

internal fun renderIdentifier(name: String): String {
	val hasOrdinaryCharacters =
		name.isNotEmpty() &&
			(name.first().isLetter() || name.first() == '_') &&
			name.drop(1).all { it.isLetterOrDigit() || it == '_' }
	val isPlainIdentifier =
		Name.isValidIdentifier(name) &&
			hasOrdinaryCharacters &&
			name !in KOTLIN_HARD_KEYWORDS &&
			name.none { it.isWhitespace() || it == '`' }
	return if (isPlainIdentifier) name else "`$name`"
}

private const val SNIPPET_TAB_STOP = "/*__override_tab_stop__*/"

private fun escapeSnippetText(text: String): String =
	text
		.replace("\\", "\\\\")
		.replace("$", "\\$")
		.replace("`", "\\`")
		.replace(SNIPPET_TAB_STOP, "\$0")

private fun PsiElement.isWithin(ancestor: PsiElement): Boolean {
	var current = parent
	while (current != null) {
		if (current == ancestor) return true
		current = current.parent
	}
	return false
}

private fun detectIndentUnit(
	text: String,
	fallback: String,
): String {
	var minSpaces = Int.MAX_VALUE
	for (line in text.splitToSequence('\n')) {
		if (line.isEmpty()) continue
		if (line[0] == '\t') return "\t"
		if (line[0] != ' ') continue
		val spaces = line.takeWhile { it == ' ' }.length
		// A KDoc or block comment line is aligned one space past the code, which is not an indent.
		if (line.getOrNull(spaces) == '*') continue
		if (spaces in 2 until minSpaces) minSpaces = spaces
	}
	return if (minSpaces == Int.MAX_VALUE) fallback else " ".repeat(minSpaces)
}

/**
 * The names that decide whether a type can be written short in [insertionClass]. Read once per request:
 * they are the same for every member, and finding them walks the whole file.
 */
internal class FileTypeNames(
	ktFile: KtFile,
	insertionClass: KtClassOrObject,
) {
	val packageName: String = ktFile.packageFqName.asString()

	/** The qualified name, alias and all-under flag of each import. */
	val imports: List<Triple<String, String?, Boolean>> by lazy(LazyThreadSafetyMode.NONE) {
		ktFile.importDirectives.mapNotNull { directive ->
			directive.importedFqName?.asString()?.let { Triple(it, directive.aliasName, directive.isAllUnder) }
		}
	}

	/** Names a classifier or type parameter of the file, or one [insertionClass] inherits, may take. */
	val shadowing: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
		val declared =
			ktFile.collectDescendantsOfType<KtNamedDeclaration> {
				it is KtClassOrObject || it is KtTypeAlias || it is KtTypeParameter || it.parent == ktFile
			}
		declared.mapNotNullTo(HashSet()) { it.name } + inheritedClassifierNames(insertionClass)
	}
}

/**
 * Replaces fully-qualified classifier names with short names only when the name is unambiguous.
 * Existing aliases and conflicting imports are preserved by keeping the affected type qualified.
 */
private fun shortenQualifiedTypes(
	text: String,
	typeNames: FileTypeNames,
	functionTypeParameterNames: Collection<String>,
): RenderedOverrideStub {
	val shortNameCounts =
		QUALIFIED_TYPE
			.findAll(text)
			.map { it.groupValues[1] }
			.distinct()
			.groupBy { it.substringAfterLast('.') }
	val existingImports = typeNames.imports
	val imports = linkedSetOf<String>()
	val shortened =
		QUALIFIED_TYPE.replace(text) { match ->
			val fqName = match.groupValues[1]
			if (fqName.startsWith("super.")) return@replace fqName
			val shortName = fqName.substringAfterLast('.')
			val packageName = fqName.substringBeforeLast('.')
			val direct = existingImports.firstOrNull { it.first == fqName && !it.third }
			val alias = direct?.second
			val conflictingImport =
				existingImports.any { (existingName, existingAlias, isAllUnder) ->
					!isAllUnder && (existingAlias ?: existingName.substringAfterLast('.')) == shortName &&
						existingName != fqName
				}
			val coveredByStar =
				existingImports.any { (existingName, _, isAllUnder) ->
					isAllUnder && existingName == packageName
				}
			val conflictingStarImport =
				existingImports.any { (existingName, _, isAllUnder) ->
					isAllUnder && existingName != packageName
				}
			val canShorten =
				shortNameCounts[shortName]?.size == 1 &&
					shortName !in typeNames.shadowing &&
					shortName !in functionTypeParameterNames &&
					!conflictingImport &&
					!conflictingStarImport &&
					(direct != null || (!coveredByStar && packageName !in DEFAULT_IMPORT_PACKAGES)) &&
					(alias == null || alias == shortName)
			if (!canShorten) {
				fqName
			} else {
				if (direct == null && !coveredByStar &&
					packageName !in DEFAULT_IMPORT_PACKAGES &&
					packageName != typeNames.packageName
				) {
					imports += fqName
				}
				shortName
			}
		}
	return RenderedOverrideStub(shortened, imports)
}

/**
 * Collects nested classifiers contributed by the insertion class's superclass and interface
 * hierarchy. Such classifiers can shadow an otherwise exact imported type in the class body.
 */
private fun inheritedClassifierNames(insertionClass: KtClassOrObject): Set<String> {
	val visited = mutableSetOf<PsiElement>()

	fun resolveClassifier(typeReference: KtTypeReference?): PsiElement? =
		(typeReference?.typeElement as? KtUserType)
			?.referenceExpression
			?.references
			?.asSequence()
			?.mapNotNull { it.resolve() }
			?.firstOrNull()

	fun collect(current: PsiElement): Set<String> {
		if (!visited.add(current)) return emptySet()
		return buildSet {
			when (current) {
				is KtTypeAlias -> {
					// A supertype may resolve to a typealias instead of its expanded classifier.
					resolveClassifier(current.getTypeReference())?.let { addAll(collect(it)) }
				}

				is KtClassOrObject -> {
					current.declarations.forEach { declaration ->
						when (declaration) {
							is KtClassOrObject -> declaration.name?.let(::add)
							is KtTypeAlias -> declaration.name?.let(::add)
						}
					}
					current.superTypeListEntries.forEach { entry ->
						resolveClassifier(entry.typeReference)?.let { addAll(collect(it)) }
					}
				}

				is PsiClass -> {
					current.innerClasses.forEach { nested -> nested.name?.let(::add) }
					current.supers.forEach { superClass -> addAll(collect(superClass)) }
				}
			}
		}
	}

	return collect(insertionClass)
}

private val DEFAULT_IMPORT_PACKAGES =
	setOf(
		"kotlin",
		"kotlin.annotation",
		"kotlin.collections",
		"kotlin.comparisons",
		"kotlin.io",
		"kotlin.ranges",
		"kotlin.sequences",
		"kotlin.text",
		"kotlin.jvm",
		"java.lang",
	)
