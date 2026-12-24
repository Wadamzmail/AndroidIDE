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
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.slf4j.LoggerFactory


private const val STUB_BODY = "TODO(\"Not yet implemented\")"

private val logger = LoggerFactory.getLogger("OverrideCompletionProvider")

private val QUALIFIED_TYPE =
	Regex(
		"""(?<![A-Za-z0-9_`])((?:[A-Za-z_][A-Za-z0-9_]*\.)+[A-Z][A-Za-z0-9_]*(?:\.[A-Z][A-Za-z0-9_]*)*)""",
	)

private val QUOTED_IDENTIFIER = Regex("`[^`]*`")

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
	val offset = ctx.psiElement.textRange.startOffset
	logger.debug(
		"Override completion: start file={} offset={} partial='{}' declarationContext={} declarationKind={} psi={} psiText='{}' psiRange={} initialItems={}",
		ctx.ktFile.name,
		offset,
		ctx.partial,
		ctx.declarationContext,
		ctx.declarationKind,
		ctx.psiElement.javaClass.simpleName,
		ctx.psiElement.text.replace("\n", "\\n"),
		ctx.psiElement.textRange,
		to.size,
	)
	if (ctx.declarationContext != DeclarationContext.CLASS_BODY &&
		ctx.declarationContext != DeclarationContext.OBJECT_BODY
	) {
		logger.debug("Override completion: rejected by declaration context {}", ctx.declarationContext)
		return
	}
	if (ctx.partial.isBlank()) {
		logger.debug("Override completion: rejected because partial is blank")
		return
	}

	val classOrObject = ctx.psiElement.getParentOfType<KtClassOrObject>(strict = false)
	if (classOrObject == null) {
		logger.debug("Override completion: no enclosing KtClassOrObject found")
		return
	}
	val classBody = classOrObject.body
	if (classBody?.textRange?.contains(offset) != true) {
		logger.debug("Override completion: rejected because caret offset {} is outside selected class body {}", offset, classBody?.textRange)
		return
	}
	logger.debug(
		"Override completion: selected class={} classRange={} bodyRange={} bodyContainsOffset={}",
		classOrObject.name,
		classOrObject.textRange,
		classBody?.textRange,
		classBody?.textRange?.contains(offset),
	)
	val function =
		ctx.psiElement.getParentOfType<KtNamedFunction>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val property =
		ctx.psiElement.getParentOfType<KtProperty>(strict = false)
			?.takeIf { it.isWithin(classOrObject) }
	val isFunctionName = function?.nameIdentifier?.textRange?.contains(offset) == true
	val isPropertyName = property?.nameIdentifier?.textRange?.contains(offset) == true
	val currentModifiers =
		(function?.modifierList?.text.orEmpty() + " " + property?.modifierList?.text.orEmpty())
			.split(Regex("\\s+"))
			.filter(String::isNotBlank)
			.toSet()
	val isExistingOverride = "override" in currentModifiers
	logger.debug(
		"Override completion: function={} functionRange={} functionNameRange={} property={} propertyRange={} propertyNameRange={} isFunctionName={} isPropertyName={} modifiers={}",
		function?.name,
		function?.textRange,
		function?.nameIdentifier?.textRange,
		property?.name,
		property?.textRange,
		property?.nameIdentifier?.textRange,
		isFunctionName,
		isPropertyName,
		currentModifiers,
	)

	if ((function != null && !isFunctionName) || (property != null && !isPropertyName)) {
		logger.debug("Override completion: rejected inside function/property body or initializer")
		return
	}
	if (isFunctionName && function?.valueParameterList != null) {
		logger.debug("Override completion: rejected because function parameter list already exists")
		return
	}
	if (isPropertyName && property != null &&
		(property.typeReference != null || property.initializer != null || property.delegateExpression != null)
	) {
		logger.debug("Override completion: rejected because property already has type, initializer, or delegate")
		return
	}
	if ((isFunctionName || isPropertyName) && !isExistingOverride) {
		logger.debug("Override completion: rejected name-only declaration without override modifier")
		return
	}

	val classSymbol = classOrObject.symbol as? KaClassSymbol
	if (classSymbol == null) {
		logger.debug("Override completion: selected class symbol is not KaClassSymbol")
		return
	}
	logger.debug(
		"Override completion: resolved class symbol classId={} kind={} modality={} origin={}",
		classSymbol.classId,
		classSymbol.classKind,
		classSymbol.modality,
		classSymbol.origin,
	)
	val members = overridableMembers(classSymbol)
	logger.debug(
		"Override completion: overridable member collection returned count={} names={}",
		members.size,
		members.map { it.name?.asString() },
	)
	if (members.isEmpty()) {
		logger.debug("Override completion: no overridable members remain after member-scope filtering")
		return
	}

	val items = mutableListOf<CompletionItem>()
	val labels = mutableSetOf<String>()
	for (member in members) {
		abortIfCancelled()
		val name = member.name?.asString()
		if (name == null) {
			logger.debug("Override completion: skipped unnamed member {}", member)
			continue
		}
		logger.debug(
			"Override completion: inspect member name={} type={} modality={} origin={} visibility={} extension={} fakeOverrideOwner={}",
			name,
			member::class.simpleName,
			member.modality,
			member.origin,
			member.visibility,
			member.isExtension,
			member.fakeOverrideOriginal.containingSymbol,
		)
		if (!Name.isValidIdentifier(name)) {
			logger.debug("Override completion: skipped {} because Name.isValidIdentifier returned false", name)
			continue
		}
		val match = memoizedMatchLevel(ctx.matchLevelCache, name, ctx.partial)
		if (match == MatchLevel.NO_MATCH) {
			logger.debug("Override completion: skipped {} because prefix '{}' did not match", name, ctx.partial)
			continue
		}
		if (isFunctionName && member !is KaNamedFunctionSymbol) {
			logger.debug("Override completion: skipped {} because existing function declaration requires function", name)
			continue
		}
		if (isPropertyName && member !is KaPropertySymbol) {
			logger.debug("Override completion: skipped {} because existing property declaration requires property", name)
			continue
		}

		val omitDeclarationPrefix =
			(isFunctionName && member is KaNamedFunctionSymbol) ||
				(isPropertyName && member is KaPropertySymbol)
		val hasExistingTypeParameters =
			function?.takeIf { isFunctionName }?.typeParameterList != null
		if (hasExistingTypeParameters && member is KaNamedFunctionSymbol && member.typeParameters.isNotEmpty()) {
			logger.debug("Override completion: skipped {} because existing declaration already has type parameters", name)
			continue
		}
		if (isPropertyName && property?.isVar == false &&
			member is KaPropertySymbol && !member.isVal
		) {
			logger.debug("Override completion: skipped mutable property {} for existing val declaration", name)
			continue
		}
		if (omitDeclarationPrefix && member is KaNamedFunctionSymbol) {
			if (isFunctionName && member.isSuspend != ("suspend" in currentModifiers)) {
				logger.debug("Override completion: skipped {} because suspend modifier does not match", name)
				continue
			}
			if (isFunctionName && member.isInfix != ("infix" in currentModifiers)) {
				logger.debug("Override completion: skipped {} because infix modifier does not match", name)
				continue
			}
		}

		val rendered =
			renderOverrideCompletionStub(
				member = member,
				ktFile = ctx.ktFile,
				indent = leadingIndentAt(ctx.ktFile.text, offset),
				unit = detectIndentUnit(ctx.ktFile.text, indentationUnit()),
				includeDeclarationPrefix = !omitDeclarationPrefix,
				existingTypeParameters = hasExistingTypeParameters,
				existingPropertyIsVar = property?.takeIf { isPropertyName }?.isVar == true,
				insertionClass = classOrObject,
			)
		if (rendered == null) {
			logger.debug("Override completion: renderer returned null for {}", name)
			continue
		}
		if ('!' in QUOTED_IDENTIFIER.replace(rendered.text, "")) {
			logger.debug("Override completion: skipped {} because its rendered signature contains a Java platform type marker", name)
			continue
		}
		logger.debug(
			"Override completion: rendered member={} imports={} snippet='{}'",
			name,
			rendered.imports,
			rendered.text.replace("\n", "\\n"),
		)

		val item = KotlinCompletionItem()
		item.ideLabel = name
		item.matchLevel = match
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
				else -> name
			}
		item.insertTextFormat = InsertTextFormat.SNIPPET
		item.insertText = escapeSnippetText(rendered.text)
		item.snippetDescription = describeSnippet(prefix = ctx.partial)
		item.additionalEditHandler = OverrideCompletionEditHandler(ctx, rendered.imports)
		items += item
		labels += name
		logger.debug("Override completion: accepted item name={} kind={} matchLevel={}", name, item.completionKind, match)
	}

	logger.debug(
		"Override completion: candidate loop finished accepted={} labels={} totalMembers={}",
		items.size,
		labels,
		members.size,
	)
	if (items.isEmpty()) {
		logger.debug("Override completion: returning no items after candidate filtering")
		return
	}
	val before = to.size
	to.removeAll { item ->
		item.ideLabel in labels &&
			(item.completionKind == CompletionItemKind.METHOD ||
				item.completionKind == CompletionItemKind.FUNCTION ||
				item.completionKind == CompletionItemKind.PROPERTY ||
				item.completionKind == CompletionItemKind.FIELD)
	}
	val removed = before - to.size
	to.addAll(0, items)
	logger.debug(
		"Override completion: finished accepted={} removedOrdinaryItems={} outputSize={} outputLabels={}",
		items.size,
		removed,
		to.size,
		to.map { it.ideLabel },
	)
}
/** Returns inherited function/property symbols that are still overridable in [classSymbol]. */
@OptIn(KaExperimentalApi::class)
internal fun KaSession.overridableMembers(classSymbol: KaClassSymbol): List<KaCallableSymbol> {
	val callables = classSymbol.memberScope.callables.toList()
	logger.debug(
		"Override completion: member scope classId={} callableCount={} names={}",
		classSymbol.classId,
		callables.size,
		callables.map { it.name?.asString() },
	)
	return callables.mapNotNull { member ->
		abortIfCancelled()
		val name = member.name?.asString() ?: "<unnamed>"
		val owner = member.fakeOverrideOriginal.containingSymbol
		val rejection =
			when {
				member.modality == KaSymbolModality.FINAL -> "final modality"
				member.origin == KaSymbolOrigin.DELEGATED -> "delegated origin"
				owner == classSymbol -> "declared by current class"
				member.isExtension -> "extension member"
				member !is KaNamedFunctionSymbol && member !is KaPropertySymbol -> "unsupported callable kind"
				else -> null
			}
		if (rejection != null) {
			logger.debug(
				"Override completion: member-scope rejected name={} type={} modality={} origin={} owner={} reason={}",
				name,
				member::class.simpleName,
				member.modality,
				member.origin,
				owner,
				rejection,
			)
			null
		} else {
			logger.debug(
				"Override completion: member-scope accepted name={} type={} modality={} origin={} owner={}",
				name,
				member::class.simpleName,
				member.modality,
				member.origin,
				owner,
			)
			member
		}
	}.sortedBy { it.name?.asString() ?: "" }
}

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
	logger.debug(
		"Override completion: render start member={} type={} includePrefix={} existingTypeParameters={} existingPropertyIsVar={} indent='{}' unit='{}'",
		member.name?.asString(),
		member::class.simpleName,
		includeDeclarationPrefix,
		existingTypeParameters,
		existingPropertyIsVar,
		indent.replace("\t", "\\t"),
		unit.replace("\t", "\\t"),
	)
	val raw =
		when (member) {
			is KaNamedFunctionSymbol ->
				renderFunction(member, indent, unit, includeDeclarationPrefix, existingTypeParameters)
			is KaPropertySymbol ->
				renderProperty(member, indent, unit, includeDeclarationPrefix, existingPropertyIsVar)
			else -> return null
		}
	logger.debug(
		"Override completion: raw rendered member={} text='{}'",
		member.name?.asString(),
		raw.replace("\n", "\\n"),
	)
	val functionTypeParameterNames = (member as? KaNamedFunctionSymbol)?.typeParameters?.map { it.name.asString() }.orEmpty()
	val result = shortenQualifiedTypes(raw, ktFile, insertionClass, functionTypeParameterNames)
	logger.debug(
		"Override completion: final rendered member={} text='{}' imports={}",
		member.name?.asString(),
		result.text.replace("\n", "\\n"),
		result.imports,
	)
	return result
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
			val argument = when {
				parameter.isVararg -> "*$name"
				hasSeenVararg -> "$name = $name"
				else -> name
			}
			if (parameter.isVararg) hasSeenVararg = true
			argument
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
		append(indent).append(unit).append(expression).append(SNIPPET_TAB_STOP).append("\n")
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
		append(indent).append(unit).append("get() = ").append(getter).append(SNIPPET_TAB_STOP)
		if (!property.isVal || existingPropertyIsVar) {
			append("\n").append(indent).append(unit).append("set(value) { ").append(setter).append(" }")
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
	logger.debug(
		"Override completion: resolve super member={} directlyOverriddenCount={} candidateCount={} candidates={}",
		member.name?.asString(),
		directlyOverridden.size,
		candidates.size,
		candidates.map { candidate ->
			Triple(candidate.name?.asString(), candidate.modality, candidate.containingSymbol)
		},
	)
	val overridden =
		candidates.distinct().filter { candidate ->
			candidate.modality != KaSymbolModality.ABSTRACT &&
				(candidate.containingSymbol as? KaClassSymbol)?.classKind == KaClassKind.CLASS
		}
	if (overridden.size != 1) {
		logger.debug(
			"Override completion: no unique concrete class super implementation for {} (count={})",
			member.name?.asString(),
			overridden.size,
		)
		return null
	}
	val selected = overridden.single()
	val owner = selected.containingSymbol as? KaClassSymbol
	logger.debug(
		"Override completion: selected super implementation for {} from {}",
		member.name?.asString(),
		owner?.classId,
	)
	return selected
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
private fun KaSession.renderType(type: org.jetbrains.kotlin.analysis.api.types.KaType): String {
	// Java platform types are flexible types; render their lower bound because Kotlin source
	// cannot spell the platform `!` nullability marker.
	val sourceType = (type as? KaFlexibleType)?.lowerBound ?: type
	return renderName(sourceType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES)
}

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

private const val SNIPPET_TAB_STOP = "\u0000OVERRIDE_TAB_STOP\u0000"

private fun escapeSnippetText(text: String): String =
	text.replace("\\", "\\\\")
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
	functionTypeParameterNames: Collection<String> = emptyList(),
): RenderedOverrideStub {
	val matches = QUALIFIED_TYPE.findAll(text).map { it.groupValues[1] }.distinct()
	logger.debug(
		"Override completion: shortening qualified types candidates={} insertionClass={} package={}",
		matches,
		insertionClass.name,
		ktFile.packageFqName,
	)
	val shortNameCounts = matches.groupBy { it.substringAfterLast('.') }
	// Conservatively preserve qualified names that could be shadowed by a classifier or type
	// parameter declared anywhere in this file or by the insertion class.
	val inheritedTypeNames = inheritedClassifierNames(insertionClass)
	val lexicalTypeNames =
		(ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedDeclaration>() +
			ktFile.collectDescendantsOfType<KtClassOrObject>() +
			ktFile.collectDescendantsOfType<KtTypeAlias>() +
			ktFile.collectDescendantsOfType<KtTypeParameter>() +
			insertionClass.typeParameterList?.parameters.orEmpty())
			.mapNotNull { it.name }
			.toSet() + functionTypeParameterNames + inheritedTypeNames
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
					(direct != null || (!coveredByStar && packageName !in DEFAULT_IMPORT_PACKAGES)) &&
					(alias == null || alias == shortName)
			logger.debug(
				"Override completion: type shortening fqName={} shortName={} directImport={} alias={} coveredByStar={} conflictingImport={} conflictingStarImport={} lexicalCollision={} uniqueInSignature={} canShorten={}",
				fqName,
				shortName,
				direct != null,
				alias,
				coveredByStar,
				conflictingImport,
				conflictingStarImport,
				shortName in lexicalTypeNames,
				shortNameCounts[shortName]?.size == 1,
				canShorten,
			)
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
