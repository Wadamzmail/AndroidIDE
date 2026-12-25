package dev.mutwakil.androidide.lsp.kotlin.stubs

import dev.mutwakil.androidide.lsp.kotlin.compiler.index.KtSymbolIndex
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPreemptedException
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPriority
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisScheduler
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.ScheduledCancelChecker
import dev.mutwakil.androidide.lsp.kotlin.utils.renderName
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.tasks.createJobCancelChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Java source representation of one saved Kotlin source file.
 *
 * The hash is calculated from the exact on-disk bytes. A result is returned only when the pinned PSI
 * text represents those bytes (apart from a UTF-8 BOM and line-ending normalization), allowing the
 * app-layer manager to reject a result if the file changes before persistence.
 */
data class KotlinJavaStubGeneration(
	val sourceHash: String,
	val generatedStubs: Map<String, String>,
)

/**
 * First-pass Java ABI projection for declarations whose JVM shape is predictable from Kotlin source.
 *
 * This is deliberately conservative: declarations whose ABI depends on compiler-generated bridges,
 * multifile facades, value-class lowering, suspend lowering, or JVM annotations are omitted until
 * their exact bytecode contract is implemented and tested. A missing stub is safer than a Java
 * signature that compiles but points at a method that does not exist.
 */
internal object KotlinJavaStubGenerator {
	private const val UTF8_BOM = '\uFEFF'

	/**
	 * Generate stubs for [path]. Analysis runs at INDEXING priority and is retried once if an edit
	 * barrier preempts it. Every retry reacquires the pinned PSI file.
	 */
	suspend fun generate(
		index: KtSymbolIndex,
		path: Path,
	): KotlinJavaStubGeneration? {
		val delegate = createJobCancelChecker()

		suspend fun attempt(): KotlinJavaStubGeneration? {
			val sourceBytes = withContext(Dispatchers.IO) { Files.readAllBytes(path) }
			return index.withLiveKtFileAsync(path) { live ->
				live.analyzing(
					priority = AnalysisPriority.INDEXING,
					cancelChecker = ScheduledCancelChecker(delegate),
				) { ktFile ->
					delegate.abortIfCancelled()
					if (live.isStale || !matchesDiskSnapshot(ktFile.text, sourceBytes)) {
						return@analyzing null
					}
					val generated = renderFile(ktFile, delegate)
					delegate.abortIfCancelled()
					if (live.isStale) null else KotlinJavaStubGeneration(sha256(sourceBytes), generated)
				}
			}
		}

		return try {
			attempt()
		} catch (preempted: AnalysisPreemptedException) {
			withContext(Dispatchers.IO) { AnalysisScheduler.awaitNoBarrier(delegate) }
			attempt()
		}
	}

	private fun matchesDiskSnapshot(psiText: String, sourceBytes: ByteArray): Boolean {
		val diskText = String(sourceBytes, StandardCharsets.UTF_8)
		return normalizeSourceText(psiText) == normalizeSourceText(diskText)
	}

	private fun normalizeSourceText(text: String): String =
		text.removePrefix(UTF8_BOM.toString()).replace("\r\n", "\n").replace('\r', '\n')

	private fun sha256(bytes: ByteArray): String =
		MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderFile(file: KtFile, cancelChecker: ICancelChecker): Map<String, String> {
		val packageName = file.packageFqName.asString()
		val packagePath = packageName.replace('.', '/')
		val outputs = linkedMapOf<String, String>()
		val facadeMembers = mutableListOf<String>()

		for (declaration in file.declarations) {
			cancelChecker.abortIfCancelled()
			when (declaration) {
				is KtNamedFunction -> renderFunction(declaration, isStatic = true)?.let(facadeMembers::add)
				is KtProperty -> renderProperty(declaration, isStatic = true)?.let(facadeMembers::add)
				is KtClass -> {
					val name = declaration.name?.toJavaIdentifier() ?: continue
					val rendered = renderClass(declaration, cancelChecker) ?: continue
					val relativePath = listOf(packagePath, "$name.java").filter(String::isNotEmpty).joinToString("/")
					outputs[relativePath] = javaFile(packageName, rendered)
				}
			}
		}

		val hasCustomFacadeName =
			file.fileAnnotationList?.annotationEntries?.any { it.shortName?.asString() == "JvmName" } == true
		if (facadeMembers.isNotEmpty() && !hasCustomFacadeName) {
			val facadeName = file.name.removeSuffix(".kt").toJavaIdentifier() + "Kt"
			val body =
				buildString {
					append("public final class ").append(facadeName).append(" {\n")
					append("\tprivate ").append(facadeName).append("() {}\n")
					facadeMembers.forEach { append(it.prependIndent("\t")).append('\n') }
					append("}\n")
				}
			val relativePath = listOf(packagePath, "$facadeName.java").filter(String::isNotEmpty).joinToString("/")
			outputs[relativePath] = javaFile(packageName, body)
		}

		return outputs
	}

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderClass(declaration: KtClass, cancelChecker: ICancelChecker): String? {
		val symbol = declaration.symbol as? KaClassSymbol ?: return null
		if (symbol.classKind != KaClassKind.CLASS && symbol.classKind != KaClassKind.INTERFACE) return null
		if (!symbol.isJavaVisible() || declaration.isData() || declaration.isValue() || declaration.isInline()) return null

		val name = declaration.name?.toJavaIdentifier() ?: return null
		val isInterface = symbol.classKind == KaClassKind.INTERFACE
		val modifiers =
			buildString {
				append("public ")
				if (!isInterface) {
					when (symbol.modality) {
						org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality.ABSTRACT,
						org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality.SEALED,
						-> append("abstract ")
						org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality.FINAL -> append("final ")
						else -> Unit
					}
				}
			}
		val kind = if (isInterface) "interface" else "class"
		val typeParameters = renderTypeParameters(symbol.typeParameters)
		// Inheritance is omitted until the generator can distinguish class and interface supertypes
		// and preserve their generic arguments without guessing at the JVM signature.
		if (symbol.superTypes.any {
				JavaTypeMapper.render(renderName(it, KaTypeRendererForSource.WITH_QUALIFIED_NAMES)) != "java.lang.Object"
			}
		) return null
		val members = mutableListOf<String>()

		if (!isInterface) {
			members += renderConstructors(declaration, name) ?: return null
			declaration.primaryConstructor?.valueParameters
				.orEmpty()
				.filter(KtParameter::hasValOrVar)
				.forEach { parameter -> renderConstructorProperty(parameter)?.let(members::add) }
		}

		for (member in declaration.declarations) {
			cancelChecker.abortIfCancelled()
			when (member) {
				is KtNamedFunction -> renderFunction(member, isStatic = false, isInterface = isInterface)?.let(members::add)
				is KtProperty -> renderProperty(member, isStatic = false, isInterface = isInterface)?.let(members::add)
				// Nested classes and type aliases need binary-name and enclosing-class modelling.
			}
		}

		return buildString {
			append(modifiers).append(kind).append(' ').append(name).append(typeParameters).append(" {\n")
			members.forEach { append(it.prependIndent("\t")).append('\n') }
			append('}')
		}
	}

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderConstructors(declaration: KtClass, className: String): List<String>? {
		val constructors = mutableListOf<String>()
		val primary = declaration.primaryConstructor
		if (primary != null) {
			val visibility = primary.constructorVisibility()
			val parameters = primary.valueParameters.map { renderParameter(it) ?: return null }
			constructors += "$visibility $className(${parameters.joinToString(", ")}) {}"
		} else if (declaration.secondaryConstructors.isEmpty()) {
			constructors += "public $className() {}"
		}

		for (constructor: KtSecondaryConstructor in declaration.secondaryConstructors) {
			val visibility =
				constructor.constructorVisibility()
			val parameters = constructor.valueParameters.map { renderParameter(it) ?: return null }
			constructors += "$visibility $className(${parameters.joinToString(", ")}) {}"
		}
		return constructors
	}

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderFunction(
		declaration: KtNamedFunction,
		isStatic: Boolean,
		isInterface: Boolean = false,
	): String? {
		val symbol = declaration.symbol as? KaNamedFunctionSymbol ?: return null
		if (!symbol.isJavaVisible() || symbol.isSuspend || declaration.hasJvmAbiAnnotation()) return null
		// A source extension is represented by a static JVM method with its receiver as parameter 0.
		val parameters = buildList {
			symbol.receiverType?.let { add("receiver : ${JavaTypeMapper.render(renderName(it, KaTypeRendererForSource.WITH_QUALIFIED_NAMES))}") }
			symbol.valueParameters.forEach { parameter ->
				val type = JavaTypeMapper.render(renderName(parameter.returnType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES))
				val renderedType = if (parameter.isVararg) type.removeSuffix("[]") + "..." else type
				add("${parameter.name.asString().toJavaIdentifier()} : $renderedType")
			}
		}
		val returnType =
			JavaTypeMapper.render(
				renderName(symbol.returnType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES),
				isReturnType = true,
			)
		val methodName = declaration.name?.toJavaIdentifier() ?: return null
		val genericPrefix = renderTypeParameters(symbol.typeParameters).let { if (it.isEmpty()) "" else "$it " }
		val visibility = symbol.visibility.toJavaVisibility()
		val modifiers =
			when {
				isStatic -> "$visibility static native"
				isInterface -> visibility
				else -> "$visibility native"
			}
		return "$modifiers $genericPrefix$returnType $methodName(${parameters.joinToString(", ")})".replace(" : ", " ") + ";"
	}

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderProperty(
		declaration: KtProperty,
		isStatic: Boolean,
		isInterface: Boolean = false,
	): String? {
		val symbol = declaration.symbol as? KaPropertySymbol ?: return null
		if (!symbol.isJavaVisible() || symbol.isExtension || declaration.hasModifier(KtTokens.CONST_KEYWORD) || declaration.hasJvmAbiAnnotation()) return null
		val type =
			JavaTypeMapper.render(
				renderName(symbol.returnType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES),
			)
		val propertyName = declaration.name?.toJavaIdentifier() ?: return null
		val booleanIsProperty = type == "boolean" && propertyName.startsWith("is") && propertyName.length > 2 && propertyName[2].isUpperCase()
		val suffix = propertyName.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
		val setterSuffix = if (booleanIsProperty) propertyName.removePrefix("is") else suffix
		val getter = if (booleanIsProperty) propertyName else "get$suffix"
		val visibility = symbol.visibility.toJavaVisibility()
		val getterPrefix =
			when {
				isStatic -> "$visibility static native"
				isInterface -> visibility
				else -> "$visibility native"
			}
		val setterVisibility =
			when {
				symbol.isVal -> null
				declaration.setter?.hasModifier(KtTokens.PRIVATE_KEYWORD) == true -> null
				declaration.setter?.hasModifier(KtTokens.INTERNAL_KEYWORD) == true -> null
				declaration.setter?.hasModifier(KtTokens.PROTECTED_KEYWORD) == true -> "protected"
				else -> visibility
			}
		val setterPrefix =
			setterVisibility?.let {
				when {
					isStatic -> "$it static native"
					isInterface -> it
					else -> "$it native"
				}
			}
		return buildString {
			append(getterPrefix).append(' ').append(type).append(' ').append(getter).append("();")
			if (setterPrefix != null) {
				append('\n').append(setterPrefix).append(" void set").append(setterSuffix).append('(')
				append(type).append(" value);")
			}
		}
	}

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderParameter(parameter: KtParameter): String? {
		val symbol = parameter.symbol as? KaValueParameterSymbol ?: return null
		val type = JavaTypeMapper.render(renderName(symbol.returnType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES))
		val renderedType = if (symbol.isVararg) type.removeSuffix("[]") + "..." else type
		val name = symbol.name.asString().toJavaIdentifier()
		return "$renderedType $name"
	}

	private fun renderTypeParameters(parameters: List<org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol>): String =
		if (parameters.isEmpty()) "" else parameters.joinToString(", ", "<", ">") { it.name.asString().toJavaIdentifier() }

	private fun org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol.isJavaVisible(): Boolean =
		visibility == KaSymbolVisibility.PUBLIC || visibility == KaSymbolVisibility.PROTECTED

	private fun KaClassSymbol.isJavaVisible(): Boolean =
		visibility == KaSymbolVisibility.PUBLIC || visibility == KaSymbolVisibility.PROTECTED

	private fun KaSymbolVisibility.toJavaVisibility(): String =
		if (this == KaSymbolVisibility.PROTECTED) "protected" else "public"

	private fun KtDeclaration.hasJvmAbiAnnotation(): Boolean =
		annotationEntries.any { it.shortName?.asString() in JVM_ABI_ANNOTATIONS } ||
			(this is KtProperty &&
				(getter?.annotationEntries.orEmpty().any { it.shortName?.asString() in JVM_ABI_ANNOTATIONS } ||
					setter?.annotationEntries.orEmpty().any { it.shortName?.asString() in JVM_ABI_ANNOTATIONS }))

	private fun org.jetbrains.kotlin.psi.KtConstructor<*>.constructorVisibility(): String =
		when {
			hasModifier(KtTokens.PRIVATE_KEYWORD) -> "private"
			hasModifier(KtTokens.PROTECTED_KEYWORD) -> "protected"
			else -> "public"
		}

	private val JVM_ABI_ANNOTATIONS =
		setOf("JvmName", "JvmStatic", "JvmField", "JvmOverloads", "JvmSynthetic")

	@OptIn(KaExperimentalApi::class)
	private fun KaSession.renderConstructorProperty(parameter: KtParameter): String? {
		if (parameter.hasModifier(KtTokens.PRIVATE_KEYWORD) || parameter.hasModifier(KtTokens.INTERNAL_KEYWORD)) return null
		if (parameter.annotationEntries.any { it.shortName?.asString() in JVM_ABI_ANNOTATIONS }) return null
		val symbol = parameter.symbol as? KaValueParameterSymbol ?: return null
		val type = JavaTypeMapper.render(renderName(symbol.returnType, KaTypeRendererForSource.WITH_QUALIFIED_NAMES))
		val name = symbol.name.asString().toJavaIdentifier()
		val booleanIsProperty = type == "boolean" && name.startsWith("is") && name.length > 2 && name[2].isUpperCase()
		val suffix = name.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
		val setterSuffix = if (booleanIsProperty) name.removePrefix("is") else suffix
		val getter = if (booleanIsProperty) name else "get$suffix"
		return buildString {
			append(if (parameter.hasModifier(KtTokens.PROTECTED_KEYWORD)) "protected native " else "public native ").append(type).append(' ').append(getter).append("();")
			if (parameter.valOrVarKeyword?.node?.elementType == KtTokens.VAR_KEYWORD) {
				append('\n').append(if (parameter.hasModifier(KtTokens.PROTECTED_KEYWORD)) "protected native void set" else "public native void set").append(setterSuffix).append('(').append(type).append(" value);")
			}
		}
	}

	private fun javaFile(packageName: String, body: String): String =
		buildString {
			if (packageName.isNotEmpty()) append("package ").append(packageName).append(";\n\n")
			append(body)
		}

	private fun String.toJavaIdentifier(): String {
		val unquoted = removeSurrounding("`")
		val sanitized = unquoted.mapIndexed { index, char ->
			if ((if (index == 0) Character.isJavaIdentifierStart(char) else Character.isJavaIdentifierPart(char))) char else '_'
		}.joinToString("")
		return if (sanitized in JAVA_KEYWORDS) "${sanitized}_" else sanitized.ifEmpty { "_" }
	}

	private val JAVA_KEYWORDS =
		setOf(
			"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
			"continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
			"for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
			"new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
			"super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
			"volatile", "while", "true", "false", "null", "_",
		)
}

/**
 * Maps the qualified Kotlin source rendering used by the Analysis API to Java source types.
 *
 * Primitive types are boxed in generic positions and when nullable. This parser intentionally handles
 * nested generic arguments instead of using a flat replacement table.
 */
internal object JavaTypeMapper {
	private val primitives =
		mapOf(
			"kotlin.Boolean" to "boolean",
			"kotlin.Byte" to "byte",
			"kotlin.Char" to "char",
			"kotlin.Short" to "short",
			"kotlin.Int" to "int",
			"kotlin.Long" to "long",
			"kotlin.Float" to "float",
			"kotlin.Double" to "double",
		)
	private val boxed =
		mapOf(
			"boolean" to "java.lang.Boolean",
			"byte" to "java.lang.Byte",
			"char" to "java.lang.Character",
			"short" to "java.lang.Short",
			"int" to "java.lang.Integer",
			"long" to "java.lang.Long",
			"float" to "java.lang.Float",
			"double" to "java.lang.Double",
		)

	fun render(sourceType: String, isReturnType: Boolean = false, genericArgument: Boolean = false): String {
		val source = sourceType.trim().removeSuffix("!")
		if (source == "*") return "?"
		if (source.startsWith("out ")) return "? extends ${render(source.removePrefix("out "), genericArgument = true)}"
		if (source.startsWith("in ")) return "? super ${render(source.removePrefix("in "), genericArgument = true)}"
		if (" -> " in source || source.startsWith("suspend ")) return "kotlin.jvm.functions.Function1"
		if (source.startsWith("kotlin.Function")) {
			val arity = source.substringAfter("kotlin.Function", "").takeWhile(Char::isDigit)
			if (arity.isNotEmpty()) return "kotlin.jvm.functions.Function$arity"
		}
		val nullable = source.endsWith("?")
		val nonNull = source.removeSuffix("?")
		val genericStart = nonNull.indexOf('<')
		val rawName = if (genericStart < 0) nonNull else nonNull.substring(0, genericStart)
		val arguments =
			if (genericStart < 0 || !nonNull.endsWith(">")) emptyList()
			else splitTypeArguments(nonNull.substring(genericStart + 1, nonNull.length - 1))
		val primitive = primitives[rawName]
		if (primitive != null) {
			return if (nullable || genericArgument) boxed.getValue(primitive) else primitive
		}
		if (rawName == "kotlin.Unit") return if (isReturnType && !nullable) "void" else "kotlin.Unit"
		val mapped =
			when (rawName) {
				"kotlin.Any" -> "java.lang.Object"
				"kotlin.Nothing" -> "java.lang.Void"
				"kotlin.String" -> "java.lang.String"
				"kotlin.Throwable" -> "java.lang.Throwable"
				"kotlin.CharSequence" -> "java.lang.CharSequence"
				"kotlin.Number" -> "java.lang.Number"
				"kotlin.Comparable" -> "java.lang.Comparable"
				"kotlin.collections.Iterable", "kotlin.collections.MutableIterable" -> "java.lang.Iterable"
				"kotlin.collections.Iterator", "kotlin.collections.MutableIterator" -> "java.util.Iterator"
				"kotlin.collections.Collection", "kotlin.collections.MutableCollection" -> "java.util.Collection"
				"kotlin.collections.List", "kotlin.collections.MutableList" -> "java.util.List"
				"kotlin.collections.Set", "kotlin.collections.MutableSet" -> "java.util.Set"
				"kotlin.collections.Map", "kotlin.collections.MutableMap" -> "java.util.Map"
				"kotlin.Array" -> "java.lang.Object[]"
				"kotlin.BooleanArray" -> "boolean[]"
				"kotlin.ByteArray" -> "byte[]"
				"kotlin.CharArray" -> "char[]"
				"kotlin.ShortArray" -> "short[]"
				"kotlin.IntArray" -> "int[]"
				"kotlin.LongArray" -> "long[]"
				"kotlin.FloatArray" -> "float[]"
				"kotlin.DoubleArray" -> "double[]"
				else -> rawName
			}
		if (arguments.isEmpty()) return mapped
		if (rawName == "kotlin.Array") return render(arguments.singleOrNull() ?: "kotlin.Any", genericArgument = true) + "[]"
		return mapped + arguments.joinToString(", ", "<", ">") { render(it, genericArgument = true) }
	}

	private fun splitTypeArguments(value: String): List<String> {
		val result = mutableListOf<String>()
		var depth = 0
		var start = 0
		value.forEachIndexed { index, char ->
			when (char) {
				'<' -> depth++
				'>' -> depth--
				',' -> if (depth == 0) {
					result += value.substring(start, index).trim()
					start = index + 1
				}
			}
		}
		if (start < value.length) result += value.substring(start).trim()
		return result
	}
}
