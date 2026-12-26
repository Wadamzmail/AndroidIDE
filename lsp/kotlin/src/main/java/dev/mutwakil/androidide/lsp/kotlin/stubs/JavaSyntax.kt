package dev.mutwakil.androidide.lsp.kotlin.stubs

import org.jetbrains.kotlin.com.intellij.psi.PsiType

/** Words Java reserves. Kotlin allows most as names, and Java source then has no way to write them. */
private val JAVA_RESERVED_WORDS =
	setOf(
		"abstract",
		"assert",
		"boolean",
		"break",
		"byte",
		"case",
		"catch",
		"char",
		"class",
		"const",
		"continue",
		"default",
		"do",
		"double",
		"else",
		"enum",
		"extends",
		"final",
		"finally",
		"float",
		"for",
		"goto",
		"if",
		"implements",
		"import",
		"instanceof",
		"int",
		"interface",
		"long",
		"native",
		"new",
		"package",
		"private",
		"protected",
		"public",
		"return",
		"short",
		"static",
		"strictfp",
		"super",
		"switch",
		"synchronized",
		"this",
		"throw",
		"throws",
		"transient",
		"try",
		"void",
		"volatile",
		"while",
		"true",
		"false",
		"null",
		"_",
	)

internal fun isJavaIdentifier(name: String): Boolean =
	name.isNotEmpty() &&
		Character.isJavaIdentifierStart(name[0]) &&
		name.all(Character::isJavaIdentifierPart) &&
		name !in JAVA_RESERVED_WORDS

/** [value] as a Java constant expression of [type], or null when it is not a compile-time constant. */
internal fun javaLiteral(
	value: Any?,
	type: PsiType,
): String? =
	when (value) {
		is Boolean -> value.toString()
		is Char -> "'${escapeJava(value)}'"
		is String -> value.asSequence().joinToString("", "\"", "\"", transform = ::escapeJava)
		is Long -> "${value}L"
		is Float -> floatingLiteral(value.toDouble(), "java.lang.Float") { "${value}f" }
		is Double -> floatingLiteral(value, "java.lang.Double") { value.toString() }
		is Number -> "(${type.canonicalText}) $value"
		else -> null
	}

private inline fun floatingLiteral(
	value: Double,
	owner: String,
	finite: () -> String,
): String =
	when {
		value.isNaN() -> "$owner.NaN"
		value == Double.POSITIVE_INFINITY -> "$owner.POSITIVE_INFINITY"
		value == Double.NEGATIVE_INFINITY -> "$owner.NEGATIVE_INFINITY"
		else -> finite()
	}

private fun escapeJava(char: Char): String =
	when (char) {
		'\n' -> "\\n"
		'\r' -> "\\r"
		'\t' -> "\\t"
		'"' -> "\\\""
		'\'' -> "\\'"
		'\\' -> "\\\\"
		in ' '..'~' -> char.toString()
		else -> "\\u%04x".format(char.code)
	}
