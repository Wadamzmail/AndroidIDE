package dev.mutwakil.androidide.lsp.kotlin.stubs

import org.jetbrains.kotlin.com.intellij.psi.PsiAnnotationMethod
import org.jetbrains.kotlin.com.intellij.psi.PsiArrayType
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiClassType
import org.jetbrains.kotlin.com.intellij.psi.PsiEnumConstant
import org.jetbrains.kotlin.com.intellij.psi.PsiField
import org.jetbrains.kotlin.com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.com.intellij.psi.PsiModifier
import org.jetbrains.kotlin.com.intellij.psi.PsiModifierListOwner
import org.jetbrains.kotlin.com.intellij.psi.PsiPrimitiveType
import org.jetbrains.kotlin.com.intellij.psi.PsiSubstitutor
import org.jetbrains.kotlin.com.intellij.psi.PsiType
import org.jetbrains.kotlin.com.intellij.psi.PsiTypeParameterListOwner
import org.jetbrains.kotlin.com.intellij.psi.PsiWildcardType
import org.jetbrains.kotlin.com.intellij.psi.util.TypeConversionUtil

/**
 * Prints a light class as a Java source file javac can compile.
 *
 * The light class already carries the JVM shape Kotlin compiles to (accessors, `@Jvm*` annotations,
 * companions, overloads, variance), so this only prints: it must not make ABI decisions of its own.
 * What it leaves out is what Java cannot name: private members and mangled names.
 *
 * Bodies are the smallest that type-check, because javac attributes a source it reads from the
 * source path as well.
 *
 * Use one instance per file, inside the analysis session that owns the light class.
 */
internal class JavaStubRenderer(
	private val checkCancelled: () -> Unit,
) {
	/** Whether a rendered type did not resolve, so the stub is worth regenerating later. */
	var hasUnresolvedTypes = false
		private set

	private val out = StringBuilder()
	private var depth = 0

	fun render(
		topLevelClass: PsiClass,
		packageName: String,
	): String {
		if (packageName.isNotEmpty()) {
			line("package $packageName;")
			line("")
		}
		renderClass(topLevelClass, isNested = false)
		return out.toString()
	}

	private fun renderClass(
		cls: PsiClass,
		isNested: Boolean,
	) {
		val kind = Kind.of(cls)
		val header =
			buildString {
				append(deprecation(cls.isDeprecated)).append(visibility(cls))
				if (isNested && cls.hasModifierProperty(PsiModifier.STATIC)) append("static ")
				if (kind == Kind.CLASS) {
					if (cls.hasModifierProperty(PsiModifier.ABSTRACT)) append("abstract ")
					if (cls.hasModifierProperty(PsiModifier.FINAL)) append("final ")
				}
				append(kind.keyword).append(' ').append(cls.name).append(typeParameters(cls))
				append(supertypes(cls, kind)).append(" {")
			}
		line(header)
		depth++
		if (kind == Kind.ENUM) {
			line(enumConstants(cls).joinToString(", ", postfix = ";"))
		}
		cls.fields.forEach { field ->
			checkCancelled()
			if (field !is PsiEnumConstant && isNameable(field, field.name)) renderField(field)
		}
		if (kind == Kind.CLASS) renderConstructors(cls)
		renderMethods(cls, kind)
		cls.innerClasses.forEach { inner ->
			checkCancelled()
			// DefaultImpls repeats the interface's own members as statics.
			if (isNameable(inner, inner.name) && !(kind == Kind.INTERFACE && inner.name == DEFAULT_IMPLS)) {
				renderClass(inner, isNested = true)
			}
		}
		depth--
		line("}")
	}

	private fun enumConstants(cls: PsiClass): List<String> =
		cls.fields
			.filterIsInstance<PsiEnumConstant>()
			.map { it.name }
			.filter(::isJavaIdentifier)

	private fun supertypes(
		cls: PsiClass,
		kind: Kind,
	): String {
		val extended = cls.extendsListTypes.filterNot { it.canonicalText == JAVA_LANG_OBJECT }.map(::typeText)
		val implemented = cls.implementsListTypes.map(::typeText)
		return when (kind) {
			Kind.CLASS -> clause("extends", extended) + clause("implements", implemented)
			Kind.INTERFACE -> clause("extends", extended + implemented)
			Kind.ENUM -> clause("implements", implemented)
			Kind.ANNOTATION -> ""
		}
	}

	private fun clause(
		keyword: String,
		types: List<String>,
	) = if (types.isEmpty()) "" else types.distinct().joinToString(", ", " $keyword ")

	private fun typeParameters(owner: PsiTypeParameterListOwner): String {
		val parameters = owner.typeParameters
		if (parameters.isEmpty()) return ""
		return parameters.joinToString(", ", "<", ">") { parameter ->
			val bounds = parameter.extendsListTypes.map(::typeText).filterNot { it == JAVA_LANG_OBJECT }
			parameter.name + if (bounds.isEmpty()) "" else bounds.joinToString(" & ", " extends ")
		}
	}

	private fun renderField(field: PsiField) {
		val type = field.type
		val isFinal = field.hasModifierProperty(PsiModifier.FINAL)
		val declaration =
			buildString {
				append(deprecation(field.isDeprecated)).append(visibility(field))
				if (field.hasModifierProperty(PsiModifier.STATIC)) append("static ")
				if (isFinal) append("final ")
				append(typeText(type)).append(' ').append(field.name)
				if (isFinal) append(" = ").append(javaLiteral(field.computeConstantValue(), type) ?: placeholder(type))
				append(';')
			}
		line(declaration)
	}

	private fun renderConstructors(cls: PsiClass) {
		val superCall = superCall(cls)
		val constructors = cls.constructors
		if (constructors.isEmpty()) {
			// Without this javac would add a public one.
			line("private ${cls.name}() { $superCall}")
			return
		}
		constructors.distinctBy(::signature).forEach { constructor ->
			checkCancelled()
			line(
				deprecation(constructor.isDeprecated) + visibility(constructor) + typeParameters(constructor).spaced() +
					cls.name + parameters(constructor) + throwsClause(constructor) + " { $superCall}",
			)
		}
	}

	/** An explicit super call when the superclass has no constructor the implicit one could call. */
	private fun superCall(cls: PsiClass): String {
		val candidates =
			cls.superClass
				?.constructors
				.orEmpty()
				.filterNot { it.hasModifierProperty(PsiModifier.PRIVATE) }
		if (candidates.isEmpty() || candidates.any { it.parameterList.isEmpty }) return ""
		val target = candidates.minBy { it.parameterList.parametersCount }
		val isOverloaded = candidates.count { it.parameterList.parametersCount == target.parameterList.parametersCount } > 1
		val substitutor =
			cls.extendsListTypes
				.firstOrNull()
				?.resolveGenerics()
				?.substitutor ?: PsiSubstitutor.EMPTY
		val arguments =
			target.parameterList.parameters.filterNot { it.isVarArgs }.joinToString(", ") { parameter ->
				val type = parameter.type
				when {
					type is PsiPrimitiveType -> {
						placeholder(type)
					}

					// Picks the overload. The superclass's type parameters mean nothing here, so they are
					// substituted, or erased where nothing replaces them.
					isOverloaded -> {
						val argument = substitutor.substitute(type).takeUnless { target.hasTypeParameters() }
						"(${typeText(argument ?: TypeConversionUtil.erasure(type))}) null"
					}

					else -> {
						"null"
					}
				}
			}
		return "super($arguments); "
	}

	private fun renderMethods(
		cls: PsiClass,
		kind: Kind,
	) {
		val seen = HashSet<String>()
		cls.methods.forEach { method ->
			checkCancelled()
			val isImplicit = kind == Kind.ENUM && method.name in ENUM_IMPLICIT_METHODS && method.hasModifierProperty(PsiModifier.STATIC)
			if (!method.isConstructor && !isImplicit && isNameable(method, method.name) && seen.add(signature(method))) {
				renderMethod(method, kind)
			}
		}
	}

	private fun renderMethod(
		method: PsiMethod,
		kind: Kind,
	) {
		// An enum's abstract method is implemented by its entries, whose bodies are not rendered.
		val isAbstract = method.hasModifierProperty(PsiModifier.ABSTRACT) && kind != Kind.ENUM
		val isStatic = method.hasModifierProperty(PsiModifier.STATIC)
		val declaration =
			buildString {
				append(deprecation(method.isDeprecated)).append(visibility(method))
				if (isStatic) append("static ")
				when (kind) {
					Kind.INTERFACE -> {
						if (!isStatic && !isAbstract) append("default ")
					}

					Kind.ANNOTATION -> {
						Unit
					}

					else -> {
						if (isAbstract) append("abstract ")
						if (method.hasModifierProperty(PsiModifier.FINAL)) append("final ")
					}
				}
				append(typeParameters(method).spaced())
				append(method.returnType?.let(::typeText) ?: "void").append(' ').append(method.name)
				append(parameters(method)).append(throwsClause(method))
				if (kind == Kind.ANNOTATION) {
					append(annotationDefault(method)).append(';')
				} else {
					append(if (isAbstract) ";" else " { throw null; }")
				}
			}
		line(declaration)
	}

	private fun parameters(method: PsiMethod): String =
		method.parameterList.parameters
			.mapIndexed { index, parameter ->
				// Kotlin names a default setter's parameter `<set-?>`.
				val fallback = if (method.parameterList.parametersCount == 1) "value" else "p$index"
				val name = parameter.name.takeIf(::isJavaIdentifier) ?: fallback
				"${typeText(parameter.type)} $name"
			}.joinToString(", ", "(", ")")

	private fun throwsClause(method: PsiMethod): String = clause("throws", method.throwsList.referencedTypes.map(::typeText))

	/** Only whether a default exists matters to Java callers, so an unprintable one becomes a placeholder. */
	private fun annotationDefault(method: PsiMethod): String {
		if (!hasDefault(method)) return ""
		val type = method.returnType ?: return ""
		return " default ${annotationValue(type)}"
	}

	private fun hasDefault(method: PsiMethod) = (method as? PsiAnnotationMethod)?.defaultValue != null

	/** Some value an annotation attribute of [type] may have. */
	private fun annotationValue(type: PsiType): String {
		if (type is PsiArrayType) return "{}"
		if (type is PsiPrimitiveType) return primitiveZero(type)
		if (type.canonicalText == JAVA_LANG_STRING) return "\"\""
		if (type !is PsiClassType) return "null"
		if (type.rawType().canonicalText == JAVA_LANG_CLASS) return "${classWithinBound(type.parameters.firstOrNull())}.class"

		val target = type.resolve()
		if (target?.isEnum == true) return "${typeText(type)}.${enumConstants(target).firstOrNull()}"
		val required = target?.methods.orEmpty().filter { !hasDefault(it) && isNameable(it, it.name) }
		return "@${typeText(type)}" +
			required.joinToString(", ", "(", ")") { "${it.name} = ${it.returnType?.let(::annotationValue)}" }
	}

	/** A class that is allowed as the `T` of a `Class<T>` with the argument [argument]. */
	private fun classWithinBound(argument: PsiType?): String {
		val bound = if (argument is PsiWildcardType) argument.bound else argument
		return bound?.let { typeText(TypeConversionUtil.erasure(it)) } ?: JAVA_LANG_OBJECT
	}

	private fun typeText(type: PsiType): String {
		if (!hasUnresolvedTypes && !resolves(type)) hasUnresolvedTypes = true
		return type.getCanonicalText(false)
	}

	/** A class that does not resolve is printed as it is written, so only an unqualified name needs the lookup. */
	private fun resolves(type: PsiType): Boolean =
		when (type) {
			is PsiArrayType -> resolves(type.componentType)
			is PsiWildcardType -> type.bound?.let(::resolves) ?: true
			is PsiClassType -> ('.' in type.rawType().canonicalText || type.resolve() != null) && type.parameters.all(::resolves)
			else -> true
		}

	private fun signature(method: PsiMethod): String =
		method.parameterList.parameters.joinToString(",", "${method.name}(", ")") { TypeConversionUtil.erasure(it.type).canonicalText }

	private fun isNameable(
		member: PsiModifierListOwner,
		name: String?,
	): Boolean = name != null && isJavaIdentifier(name) && !isMangled(name) && !member.hasModifierProperty(PsiModifier.PRIVATE)

	/** `internal` members compile to `name$module`; Java can call them but is not meant to. */
	private fun isMangled(name: String): Boolean = '$' in name

	private fun visibility(owner: PsiModifierListOwner): String =
		when {
			owner.hasModifierProperty(PsiModifier.PUBLIC) -> "public "
			owner.hasModifierProperty(PsiModifier.PROTECTED) -> "protected "
			owner.hasModifierProperty(PsiModifier.PRIVATE) -> "private "
			else -> ""
		}

	private fun deprecation(isDeprecated: Boolean) = if (isDeprecated) "@java.lang.Deprecated " else ""

	private fun String.spaced() = if (isEmpty()) "" else "$this "

	private fun line(text: String) {
		if (text.isNotEmpty()) repeat(depth) { out.append('\t') }
		out.append(text).append('\n')
	}

	/** An expression of [type] that is not a constant, so javac does not fold a value we do not know. */
	private fun placeholder(type: PsiType): String =
		if (type is PsiPrimitiveType) "(${type.canonicalText}) (${type.boxedTypeName}) null" else "null"

	private fun primitiveZero(type: PsiPrimitiveType) = if (type.canonicalText == "boolean") "false" else "(${type.canonicalText}) 0"

	private enum class Kind(
		val keyword: String,
	) {
		CLASS("class"),
		INTERFACE("interface"),
		ENUM("enum"),
		ANNOTATION("@interface"),
		;

		companion object {
			fun of(cls: PsiClass) =
				when {
					cls.isAnnotationType -> ANNOTATION
					cls.isInterface -> INTERFACE
					cls.isEnum -> ENUM
					else -> CLASS
				}
		}
	}

	private companion object {
		const val JAVA_LANG_OBJECT = "java.lang.Object"
		const val JAVA_LANG_CLASS = "java.lang.Class"
		const val JAVA_LANG_STRING = "java.lang.String"
		const val DEFAULT_IMPLS = "DefaultImpls"

		val ENUM_IMPLICIT_METHODS = setOf("values", "valueOf")
	}
}
