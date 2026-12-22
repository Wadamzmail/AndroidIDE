package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.api.describeSnippet
import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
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
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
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
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType


private const val STUB_BODY = "TODO(\"Not yet implemented\")"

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
	if (ctx.declarationContext != DeclarationContext.CLASS_BODY &&
		ctx.declarationContext != DeclarationContext.OBJECT_BODY
	) {
		return
	}
	if (ctx.partial.isBlank()) return

	val classOrObject = ctx.psiElement.getParentOfType<KtClassOrObject>(strict = false) ?: return
	val function =
		ctx.psiElement.getParentOfType<KtNamedFunction>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val property =
		ctx.psiElement.getParentOfType<KtProperty>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val offset = ctx.psiElement.textRange.startOffset
	val isFunctionName = function?.nameIdentifier?.textRange?.contains(offset) == true
	val isPropertyName = property?.nameIdentifier?.textRange?.contains(offset) == true
	val currentModifiers =
		(function?.modifierList?.text.orEmpty() + " " + property?.modifierList?.text.orEmpty())
			.split(Regex("\\s+"))
			.filter(String::isNotBlank)
			.toSet()
	val isExistingOverride = "override" in currentModifiers

	// Do not leak class-member overrides into property initializers or other declaration contexts.
	if ((function != null && !isFunctionName) || (property != null && !isPropertyName)) return
	if (isFunctionName && function?.valueParameterList != null) return
	if (isPropertyName && property != null &&
		(property.typeReference != null || property.initializer != null || property.delegateExpression != null)
	) {
		return
	}

	// A name-only completion cannot safely turn an ordinary declaration into an override.
	if ((isFunctionName || isPropertyName) && !isExistingOverride) return

	val classSymbol = classOrObject.symbol as? KaClassSymbol ?: return
	val members = overridableMembers(classSymbol)
	if (members.isEmpty()) return

	val items = mutableListOf<CompletionItem>()
	val labels = mutableSetOf<String>()
	for (member in members) {
		abortIfCancelled()
		val name = member.name?.asString() ?: continue
		if (!Name.isValidIdentifier(name)) continue

		val match = memoizedMatchLevel(ctx.matchLevelCache, name, ctx.partial)
		if (match == MatchLevel.NO_MATCH) continue

		if (isFunctionName && member !is KaNamedFunctionSymbol) continue
		if (isPropertyName && member !is KaPropertySymbol) continue

		val omitDeclarationPrefix =
			(isFunctionName && member is KaNamedFunctionSymbol) ||
				(isPropertyName && member is KaPropertySymbol)
		val hasExistingTypeParameters =
			function?.takeIf { isFunctionName }?.typeParameterList != null
		if (hasExistingTypeParameters && member is KaNamedFunctionSymbol && member.typeParameters.isNotEmpty()) {
			continue
		}
		if (isPropertyName && property?.isVar == false &&
			member is KaPropertySymbol && !member.isVal
		) {
			continue
		}
		if (omitDeclarationPrefix && member is KaNamedFunctionSymbol) {
			if (isFunctionName && member is KaNamedFunctionSymbol &&
				(member.isSuspend != ("suspend" in currentModifiers) ||
					member.isOperator != ("operator" in currentModifiers) ||
					member.isInfix != ("infix" in currentModifiers))
			) {
				continue
			}
		}

		val rendered = renderOverrideCompletionStub(
			member = member,
			ktFile = ctx.ktFile,
			indent = leadingIndentAt(ctx.ktFile.text, offset),
			unit = detectIndentUnit(ctx.ktFile.text, indentationUnit()),
			includeDeclarationPrefix = !omitDeclarationPrefix,
			existingTypeParameters = hasExistingTypeParameters,
			existingPropertyIsVar = property?.takeIf { isPropertyName }?.isVar == true,
			insertionClass = classOrObject,
		) ?: continue

		val item = KotlinCompletionItem()
		item.ideLabel = name
		item.matchLevel = match
		item.completionKind =
			if (member is KaPropertySymbol) CompletionItemKind.PROPERTY else CompletionItemKind.METHOD
		item.detail =
			when (member) {
				is KaNamedFunctionSymbol -> {
					val parameters = member.valueParameters.joinToString(", ") {
						"${it.name.asString()}: ${renderName(it.returnType)}"
					}
					"override fun $name($parameters)"
				}
				is KaPropertySymbol -> {
					"override ${if (member.isVal) "val" else "var"} $name: ${renderName(member.returnType)}"
				}
				else -> name
			}
		item.insertTextFormat = InsertTextFormat.SNIPPET
		item.insertText = rendered.text
		item.snippetDescription = describeSnippet(prefix = ctx.partial)
		item.additionalEditHandler = OverrideCompletionEditHandler(ctx, rendered.imports)
		items += item
		labels += name
	}

	if (items.isEmpty()) return
	to.removeAll { item ->
		item.ideLabel in labels &&
			(item.completionKind == CompletionItemKind.METHOD ||
				item.completionKind == CompletionItemKind.FUNCTION ||
				item.completionKind == CompletionItemKind.PROPERTY ||
				item.completionKind == CompletionItemKind.FIELD)
	}
	to.addAll(0, items)
}

/** Returns inherited function/property symbols that are still overridable in [classSymbol]. */
@OptIn(KaExperimentalApi::class)
internal fun KaSession.overridableMembers(classSymbol: KaClassSymbol): List<KaCallableSymbol> =
	classSymbol.memberScope.callables
		.filter { member ->
			abortIfCancelled()
			member.modality != KaSymbolModality.FINAL &&
				member.origin != KaSymbolOrigin.DELEGATED &&
				member.fakeOverrideOriginal.containingSymbol != classSymbol &&
				!member.isExtension
		}
		.filter { it is KaNamedFunctionSymbol || it is KaPropertySymbol }
		.sortedBy { it.name?.asString() ?: "" }
		.toList()

@OptIn(KaExperimentalApi::class)
internal fun KaSession.renderOverrideCompletionStub(
	member: KaCallableSymbol,
	ktFile: KtFile,
	indent: String,
	unit: String,
	includeDeclarationPrefix: Boolean = true,
	existingTypeParameters: Boolean = false,
	existingPropertyIsVar: Boolean = false,
	insertionClass: KtClassOrObject,
): RenderedOverrideStub? {
	val raw =
		when (member) {
			is KaNamedFunctionSymbol ->
				renderFunction(member, indent, unit, includeDeclarationPrefix, existingTypeParameters)
			is KaPropertySymbol ->
				renderProperty(member, indent, unit, includeDeclarationPrefix, existingPropertyIsVar)
			else -> return null
		}
	return shortenQualifiedTypes(raw, ktFile, insertionClass)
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
	val callArguments =
		fn.valueParameters.joinToString(", ") { parameter ->
			val name = renderIdentifier(parameter.name.asString())
			(if (parameter.isVararg) "*" else "") + name
		}
	val typeArguments =
		fn.typeParameters.takeIf { it.isNotEmpty() }?.joinToString(", ", "<", ">") {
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
		append(indent).append(unit).append(expression).append("$0\n")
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
		append(prefix).append(keyword).append(renderedName).append(": ").append(renderType(property.returnType)).append("\n")
		append(indent).append(unit).append("get() = ").append(getter).append("$0")
		if (!property.isVal || existingPropertyIsVar) {
			append("\n").append(indent).append(unit).append("set(value) { ").append(setter).append(" }")
		}
	}
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.concreteClassSuperMember(member: KaCallableSymbol): KaCallableSymbol? {
	val overridden =
		member.directlyOverriddenSymbols
			.filter { it.modality != KaSymbolModality.ABSTRACT }
			.toList()
	if (overridden.size != 1) return null
	val owner = overridden.single().containingSymbol as? KaClassSymbol ?: return null
	return overridden.single().takeIf { owner.classKind == KaClassKind.CLASS }
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.renderTypeParameters(parameters: List<KaTypeParameterSymbol>): String {
	if (parameters.isEmpty()) return ""
	return parameters.joinToString(", ", "<", ">") { parameter ->
		val bounds = parameter.upperBounds.map { renderType(it) }.filterNot { it == "kotlin.Any?" || it == "Any?" }
		if (bounds.size == 1) "${renderIdentifier(parameter.name.asString())} : ${bounds.single()}" else renderIdentifier(parameter.name.asString())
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
private fun KaSession.renderType(type: org.jetbrains.kotlin.analysis.api.types.KaType): String =
	renderName(type, KaTypeRendererForSource.WITH_QUALIFIED_NAMES)

private fun visibilityPrefix(visibility: KaSymbolVisibility): String =
	when (visibility) {
		KaSymbolVisibility.PROTECTED -> "protected "
		KaSymbolVisibility.INTERNAL -> "internal "
		else -> ""
	}

private val KOTLIN_HARD_KEYWORDS =
	setOf(
		"as", "break", "class", "continue", "do", "else", "false", "for", "fun",
		"if", "in", "interface", "is", "null", "object", "package", "return",
		"super", "this", "throw", "true", "try", "typealias", "typeof", "val",
		"var", "when", "while",
	)

private fun renderIdentifier(name: String): String {
	val isPlainIdentifier =
		Name.isValidIdentifier(name) &&
			name !in KOTLIN_HARD_KEYWORDS &&
			name.none { it.isWhitespace() || it == '`' }
	return if (isPlainIdentifier) name else "`$name`"
}

private fun PsiElement.isWithin(ancestor: PsiElement): Boolean {
	var current = parent
	while (current != null) {
		if (current == ancestor) return true
		current = current.parent
	}
	return false
}

private fun leadingIndentAt(text: String, offset: Int): String {
	val lineStart = text.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)) + 1
	return text.substring(lineStart, offset.coerceAtMost(text.length)).takeWhile { it == ' ' || it == '\t' }
}

private fun detectIndentUnit(text: String, fallback: String): String {
	var minSpaces = Int.MAX_VALUE
	for (line in text.splitToSequence('\n')) {
		if (line.isEmpty()) continue
		if (line[0] == '\t') return "\t"
		if (line[0] != ' ') continue
		val spaces = line.takeWhile { it == ' ' }.length
		if (spaces in 1 until minSpaces) minSpaces = spaces
	}
	return if (minSpaces == Int.MAX_VALUE) fallback else " ".repeat(minSpaces)
}

/**
 * Replaces fully-qualified classifier names with short names only when the name is unambiguous.
 * Existing aliases and conflicting imports are preserved by keeping the affected type qualified.
 */
private fun shortenQualifiedTypes(
	text: String,
	ktFile: KtFile,
	insertionClass: KtClassOrObject,
): RenderedOverrideStub {
	val matches = QUALIFIED_TYPE.findAll(text).map { it.groupValues[1] }.distinct()
	val shortNameCounts = matches.groupBy { it.substringAfterLast('.') }
	// Conservatively preserve qualified names that could be shadowed by a classifier or type
	// parameter declared anywhere in this file or by the insertion class.
	val lexicalTypeNames =
		(ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedDeclaration>() +
			ktFile.collectDescendantsOfType<KtClassOrObject>() +
			ktFile.collectDescendantsOfType<KtTypeAlias>() +
			ktFile.collectDescendantsOfType<KtTypeParameter>() +
			insertionClass.typeParameterList?.parameters.orEmpty())
			.mapNotNull { it.name }
			.toSet()
	val existingImports =
		ktFile.importDirectives.mapNotNull { directive ->
			directive.importedFqName?.asString()?.let { fqName ->
				Triple(fqName, directive.aliasName, directive.isAllUnder)
			}
		}
	val imports = linkedSetOf<String>()
	val shortened =
		QUALIFIED_TYPE.replace(text) { match ->
			val fqName = match.groupValues[1]
			val shortName = fqName.substringAfterLast('.')
			val packageName = fqName.substringBeforeLast('.')
			val direct = existingImports.firstOrNull { it.first == fqName && !it.third }
			val alias = direct?.second
			val conflictingImport =
				existingImports.any { (existingName, existingAlias, isAllUnder) ->
					!isAllUnder && (existingAlias ?: existingName.substringAfterLast('.')) == shortName &&
						existingName != fqName
				}
			val coveredByStar = existingImports.any { (existingName, _, isAllUnder) ->
				isAllUnder && existingName == packageName
			}
			val conflictingStarImport =
				existingImports.any { (existingName, _, isAllUnder) ->
					isAllUnder && existingName != packageName
				}
			val canShorten =
				shortNameCounts[shortName]?.size == 1 &&
					shortName !in lexicalTypeNames &&
					!conflictingImport &&
					!conflictingStarImport &&
					(alias == null || alias == shortName)
			if (!canShorten) {
				fqName
			} else {
				if (direct == null && !coveredByStar &&
					packageName !in DEFAULT_IMPORT_PACKAGES &&
					packageName != ktFile.packageFqName.asString()
				) {
					imports += fqName
				}
				shortName
			}
		}
	return RenderedOverrideStub(shortened, imports)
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
