package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.java.compiler.JavaLanguageLevel
import openjdk.source.tree.BlockTree
import openjdk.source.tree.ClassTree
import openjdk.source.tree.CompilationUnitTree
import openjdk.source.tree.LambdaExpressionTree
import openjdk.source.tree.MethodTree
import openjdk.source.tree.SwitchExpressionTree
import openjdk.source.util.TreePath
import openjdk.tools.javac.code.Source.Feature

/** The keywords a place in a Java file may hold at a [JavaLanguageLevel]. */
internal object JavaKeywords {
	enum class Context { TOP_LEVEL, CLASS_BODY, METHOD_BODY }

	private val TYPES = listOf("boolean", "byte", "char", "double", "float", "int", "long", "short", "void")

	private val LITERALS = listOf("true", "false", "null")

	private val TOP_LEVEL =
		listOf(
			"package", "import", "public", "private", "protected", "abstract", "final", "class", "interface",
			"@interface", "enum", "extends", "implements",
		)

	private val CLASS_BODY =
		TYPES + LITERALS +
			listOf(
				"public", "private", "protected", "static", "final", "native", "synchronized", "abstract",
				"default", "transient", "volatile", "class", "interface", "@interface", "enum", "extends",
				"implements", "throws",
			)

	private val METHOD_BODY =
		TYPES + LITERALS +
			listOf(
				"new", "assert", "try", "catch", "finally", "throw", "return", "break", "case", "continue",
				"default", "do", "while", "for", "switch", "if", "else", "instanceof", "final", "abstract",
				"class", "synchronized",
			)

	private val RECORD = listOf("record")

	private val SEALED = listOf("sealed", "non-sealed", "permits")

	/** [textBefore] is the source up to the word being typed. */
	fun at(
		path: TreePath,
		textBefore: CharSequence,
		level: JavaLanguageLevel,
	): List<String> {
		val inCaseLabel = isInCaseLabel(textBefore)
		return buildList {
			when (contextOf(path)) {
				Context.TOP_LEVEL -> {
					addAll(TOP_LEVEL)
					if (level.supports(Feature.UNNAMED_CLASSES)) {
						addAll(CLASS_BODY)
					}
					addTypeDeclarations(level)
				}

				Context.CLASS_BODY -> {
					addAll(CLASS_BODY)
					addTypeDeclarations(level)
				}

				Context.METHOD_BODY -> {
					addAll(METHOD_BODY)
					if (level.supports(Feature.LOCAL_VARIABLE_TYPE_INFERENCE)) {
						add("var")
					}
					// Local records came with local interfaces and enums.
					if (level.supports(Feature.RECORDS)) {
						addAll(listOf("record", "interface", "enum"))
					}
					if (level.supports(Feature.SWITCH_EXPRESSION) && yieldsValue(path)) {
						add("yield")
					}
					if (level.supports(Feature.PATTERN_SWITCH) && inCaseLabel) {
						add("when")
					}
				}
			}
		}.distinct()
	}

	fun contextOf(path: TreePath): Context =
		path.firstNotNullOfOrNull { tree ->
			when (tree) {
				// An initializer has code outside of any method.
				is SwitchExpressionTree, is LambdaExpressionTree, is BlockTree -> Context.METHOD_BODY
				is CompilationUnitTree -> Context.TOP_LEVEL
				is ClassTree -> Context.CLASS_BODY
				is MethodTree -> Context.METHOD_BODY
				else -> null
			}
		} ?: Context.TOP_LEVEL

	private fun MutableList<String>.addTypeDeclarations(level: JavaLanguageLevel) {
		if (level.supports(Feature.RECORDS)) {
			addAll(RECORD)
		}
		if (level.supports(Feature.SEALED_CLASSES)) {
			addAll(SEALED)
		}
	}

	/** Whether the code is in a switch expression, not in a lambda or class inside it. */
	private fun yieldsValue(path: TreePath): Boolean =
		path.firstNotNullOfOrNull { tree ->
			when (tree) {
				is SwitchExpressionTree -> true
				is LambdaExpressionTree, is ClassTree, is MethodTree -> false
				else -> null
			}
		} ?: false

	/** Whether a `case` before the cursor has no arrow or colon yet. A guard has no tree until it is typed. */
	private fun isInCaseLabel(textBefore: CharSequence): Boolean {
		val code = textBefore.takeLast(MAX_LABEL_LENGTH).replace(NOT_CODE, " ")
		val case = CASE.findAll(code).lastOrNull() ?: return false
		val label = code.substring(case.range.last + 1)
		return "->" !in label && label.none { it == ':' || it == ';' || it == '{' } && label.isNotBlank()
	}

	private const val MAX_LABEL_LENGTH = 500

	private val CASE = Regex("\\bcase\\s")

	/** Comments and literals, whose text may look like the end of a label. */
	private val NOT_CODE =
		Regex("/\\*[\\s\\S]*?\\*/|//[^\n]*|\"(?:\\\\.|[^\"\\\\\n])*\"|'(?:\\\\.|[^'\\\\\n])*'")
}
