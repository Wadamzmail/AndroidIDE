@file:OptIn(KaExperimentalApi::class)

package dev.mutwakil.androidide.lsp.kotlin.hover

import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import org.jetbrains.kotlin.analysis.api.KaConstantInitializerValue
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.types.Variance

/** Longer parameter lists get a line for each parameter, as Android Studio shows them. */
private const val MAX_LINE = 48

/** What every enum and every annotation class extends. */
private val IMPLIED_SUPER_TYPES = setOf(StandardClassIds.Enum, StandardClassIds.Annotation)

/** [symbol] as Kotlin would declare it, without a body; null for one that has no such form. */
internal fun KaSession.renderSignature(symbol: KaSymbol): String? =
	when (symbol) {
		is KaConstructorSymbol -> renderFunction(symbol, "constructor ${symbol.containingClassId?.shortClassName?.asString().orEmpty()}")
		is KaNamedFunctionSymbol -> renderFunction(symbol, "fun ${typeParameters(symbol)}${receiver(symbol)}${symbol.name.asString()}")
		is KaEnumEntrySymbol -> "enum entry ${symbol.name.asString()}"
		is KaValueParameterSymbol -> parameter(symbol)
		is KaPropertySymbol -> renderProperty(symbol)
		is KaVariableSymbol -> variable(symbol)
		is KaNamedClassSymbol -> renderClass(symbol)
		is KaClassSymbol -> "object" + superTypes(symbol)
		is KaTypeAliasSymbol -> "typealias ${symbol.name.asString()}${typeParameters(symbol).trimEnd()} = ${renderName(symbol.expandedType)}"
		is KaTypeParameterSymbol -> typeParameter(symbol)
		else -> null
	}

private fun KaSession.renderFunction(
	symbol: KaFunctionSymbol,
	header: String,
): String {
	val words =
		buildList {
			addAll(modifiers(symbol))
			if (symbol is KaNamedFunctionSymbol) {
				if (symbol.isOverride) add("override")
				if (symbol.isSuspend) add("suspend")
				if (symbol.isInline) add("inline")
				if (symbol.isInfix) add("infix")
				if (symbol.isOperator) add("operator")
			}
			add(header)
		}
	val start = words.joinToString(" ")
	val parameters = symbol.valueParameters.map { parameter(it) }
	val result =
		if (symbol is KaConstructorSymbol || symbol.returnType.isUnitType) "" else ": ${renderName(symbol.returnType)}"
	val oneLine = parameters.joinToString(", ", "$start(", ")$result")
	if (parameters.isEmpty() || oneLine.length <= MAX_LINE) return oneLine
	return parameters.joinToString(",\n", "$start(\n", "\n)$result") { "    $it" }
}

private fun KaSession.parameter(symbol: KaValueParameterSymbol): String {
	val vararg = if (symbol.isVararg) "vararg " else ""
	val default = if (symbol.hasDefaultValue) " = ..." else ""
	return "$vararg${symbol.name.asString()}: ${renderName(symbol.returnType)}$default"
}

private fun KaSession.renderProperty(symbol: KaPropertySymbol): String {
	val constant = (symbol as? KaKotlinPropertySymbol)?.takeIf { it.isConst }
	val words =
		buildList {
			addAll(modifiers(symbol))
			if (symbol.isOverride) add("override")
			if (constant != null) add("const")
			if ((symbol as? KaKotlinPropertySymbol)?.isLateInit == true) add("lateinit")
			add(if (symbol.isVal) "val" else "var")
			add("${typeParameters(symbol)}${receiver(symbol)}${symbol.name.asString()}: ${renderName(symbol.returnType)}")
		}
	val value = constant?.let { (it.initializer as? KaConstantInitializerValue)?.constant }
	return words.joinToString(" ") + value?.let { " = ${it.render()}" }.orEmpty()
}

private fun KaSession.variable(symbol: KaVariableSymbol): String {
	val visibility = if (symbol is KaJavaFieldSymbol) modifiers(symbol).joinToString("") { "$it " } else ""
	return "$visibility${if (symbol.isVal) "val" else "var"} ${symbol.name.asString()}: ${renderName(symbol.returnType)}"
}

private fun KaSession.renderClass(symbol: KaNamedClassSymbol): String {
	val kind =
		when (symbol.classKind) {
			KaClassKind.CLASS -> "class"
			KaClassKind.ENUM_CLASS -> "enum class"
			KaClassKind.ANNOTATION_CLASS -> "annotation class"
			KaClassKind.OBJECT -> "object"
			KaClassKind.COMPANION_OBJECT -> "companion object"
			KaClassKind.INTERFACE -> "interface"
			KaClassKind.ANONYMOUS_OBJECT -> "object"
		}
	val words =
		buildList {
			addAll(modifiers(symbol))
			if (symbol.isInner) add("inner")
			if (symbol.isData) add("data")
			if (symbol.isInline) add("value")
			if (symbol.isFun) add("fun")
			add(kind)
			add(symbol.name.asString() + typeParameters(symbol).trimEnd())
		}
	return words.joinToString(" ") + superTypes(symbol)
}

private fun KaSession.superTypes(symbol: KaClassSymbol): String {
	val shown =
		symbol.superTypes
			.filterNot { it.isAnyType || (it as? KaClassType)?.classId in IMPLIED_SUPER_TYPES }
			.map { renderName(it) }
			.filterNot { it == "Object" }
	return if (shown.isEmpty()) "" else shown.joinToString(", ", " : ")
}

/** What differs from Kotlin's defaults: `public` and `final` are not written, nor `abstract` in an interface. */
private fun KaSession.modifiers(symbol: KaDeclarationSymbol): List<String> =
	buildList {
		when (symbol.visibility) {
			KaSymbolVisibility.PRIVATE -> add("private")
			KaSymbolVisibility.PROTECTED, KaSymbolVisibility.PACKAGE_PROTECTED -> add("protected")
			KaSymbolVisibility.INTERNAL -> add("internal")
			else -> Unit
		}
		val isInterface = (symbol as? KaClassSymbol)?.classKind == KaClassKind.INTERFACE
		val isInInterface = (symbol.containingDeclaration as? KaClassSymbol)?.classKind == KaClassKind.INTERFACE
		when (symbol.modality) {
			KaSymbolModality.ABSTRACT -> if (!isInterface && !(isInInterface && symbol is KaCallableSymbol)) add("abstract")
			KaSymbolModality.OPEN -> if (!isInInterface && !(symbol as? KaNamedFunctionSymbol).isOverriding()) add("open")
			KaSymbolModality.SEALED -> add("sealed")
			else -> Unit
		}
	}

private fun KaNamedFunctionSymbol?.isOverriding(): Boolean = this?.isOverride == true

private fun KaSession.receiver(symbol: KaCallableSymbol): String =
	symbol.receiverParameter?.let { "${renderName(it.returnType)}." }.orEmpty()

/** `<T : Any> `, with the space that follows it before a name; empty without type parameters. */
private fun KaSession.typeParameters(symbol: KaDeclarationSymbol): String {
	val parameters = symbol.typeParameters
	return if (parameters.isEmpty()) "" else parameters.joinToString(", ", "<", "> ") { typeParameter(it) }
}

private fun KaSession.typeParameter(symbol: KaTypeParameterSymbol): String {
	val variance =
		when (symbol.variance) {
			Variance.IN_VARIANCE -> "in "
			Variance.OUT_VARIANCE -> "out "
			Variance.INVARIANT -> ""
		}
	val bounds = symbol.upperBounds.filterNot { it.isAnyType && it.isMarkedNullable }.map { renderName(it) }
	return (if (symbol.isReified) "reified " else "") + variance + symbol.name.asString() +
		if (bounds.isEmpty()) "" else bounds.joinToString(" & ", " : ")
}
