package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.edits.MultipleClassImportEditHandler
import dev.mutwakil.androidide.lsp.java.models.JavaCompletionItem
import dev.mutwakil.androidide.lsp.java.utils.EditHelper
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.MatchLevel
import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import jdkx.lang.model.SourceVersion
import jdkx.lang.model.element.ElementKind.ENUM
import jdkx.lang.model.element.ElementKind.ENUM_CONSTANT
import jdkx.lang.model.element.ElementKind.RECORD
import jdkx.lang.model.element.Modifier.ABSTRACT
import jdkx.lang.model.element.Modifier.SEALED
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.type.DeclaredType
import jdkx.lang.model.type.TypeMirror
import openjdk.source.tree.BindingPatternTree
import openjdk.source.tree.CaseLabelTree
import openjdk.source.tree.CaseTree
import openjdk.source.tree.ConstantCaseLabelTree
import openjdk.source.tree.ExpressionTree
import openjdk.source.tree.IdentifierTree
import openjdk.source.tree.PatternCaseLabelTree
import openjdk.source.tree.SwitchExpressionTree
import openjdk.source.tree.SwitchTree
import openjdk.source.tree.Tree
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Source.Feature
import java.nio.file.Path

/**
 * Completes a label of a `switch` statement or expression: the enum constants it has left, and where the
 * language level has them, patterns for the types of a sealed hierarchy, `null` and `default`.
 */
class SwitchLabelCompletionProvider(
	completingFile: Path,
	cursor: Long,
	compiler: JavaCompilerService,
	settings: IServerSettings,
) : IJavaCompletionProvider(cursor, completingFile, compiler, settings) {
	override fun doComplete(
		task: CompileTask,
		path: TreePath,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult {
		val (selector, cases) =
			when (val switch = path.leaf) {
				is SwitchTree -> switch.expression to switch.cases
				is SwitchExpressionTree -> switch.expression to switch.cases
				else -> return CompletionResult.EMPTY
			}
		val selectorPath = TreePath(path, selector)
		val type = Trees.instance(task.task).getTypeMirror(selectorPath)
		// A primitive has no constants of its own.
		if (type !is DeclaredType) {
			return completeIdentifier(task, selectorPath, partial, endsWithParen)
		}

		log.info("...complete switch labels of type {}", type)
		val otherLabels = labelsWithoutCursor(task, path, cases)
		val element = type.asElement() as TypeElement
		val list = mutableListOf<CompletionItem>()
		if (compiler.languageLevel.supports(Feature.PATTERN_SWITCH)) {
			addNullAndDefault(partial, cases, list)
			addPatterns(task, path, element, partial, otherLabels, list)
		}

		if (element.kind != ENUM) {
			list.addAll(completeIdentifier(task, selectorPath, partial, endsWithParen).items)
			return CompletionResult(list.distinctBy { it.completionKind to it.ideLabel })
		}

		val used = otherLabels.filterIsInstance<ConstantCaseLabelTree>().mapNotNull { constantName(it.constantExpression) }
		for (member in task.task.elements.getAllMembers(element)) {
			abortCompletionIfCancelled()
			val matchLevel = matchLevel(member.simpleName, partial)
			if (member.kind == ENUM_CONSTANT && member.simpleName.toString() !in used && matchLevel != NO_MATCH) {
				list.add(item(task, member, matchLevel))
			}
		}
		return CompletionResult(list)
	}

	private fun labelsWithoutCursor(
		task: CompileTask,
		path: TreePath,
		cases: List<CaseTree>,
	): List<CaseLabelTree> {
		val positions = Trees.instance(task.task).sourcePositions
		val root = path.compilationUnit
		return cases.flatMap { it.labels }.filterNot { label ->
			cursor in positions.getStartPosition(root, label)..positions.getEndPosition(root, label)
		}
	}

	private fun constantName(expression: ExpressionTree): String? = (expression as? IdentifierTree)?.name?.toString()

	private fun addNullAndDefault(
		partial: String,
		cases: List<CaseTree>,
		list: MutableList<CompletionItem>,
	) {
		if (cases.flatMap { it.labels }.any { it is ConstantCaseLabelTree && it.constantExpression.kind == Tree.Kind.NULL_LITERAL }) {
			return
		}
		for (label in listOf("null", "null, default")) {
			val matchLevel = matchLevel(label, partial)
			if (matchLevel != NO_MATCH) {
				list.add(keyword(label, partial, matchLevel).apply { ideSortText = "1$label" })
			}
		}
	}

	/** Patterns for what a sealed [selector] permits and no other label covers. */
	private fun addPatterns(
		task: CompileTask,
		path: TreePath,
		selector: TypeElement,
		partial: String,
		otherLabels: List<CaseLabelTree>,
		list: MutableList<CompletionItem>,
	) {
		val types = task.task.types
		val covered = coveredTypes(task, path, otherLabels)
		for (permitted in permittedTypes(selector)) {
			abortCompletionIfCancelled()
			val erased = types.erasure(permitted.asType())
			val matchLevel = matchLevel(permitted.simpleName, partial)
			if (matchLevel == NO_MATCH || covered.any { types.isSubtype(erased, it) }) {
				continue
			}

			val name = nameAt(task, path, permitted)
			val typeArguments = permitted.typeParameters.joinToString { "?" }.let { if (it.isEmpty()) "" else "<$it>" }
			list.add(patternItem(permitted, "$name$typeArguments ${variableName(permitted)}", matchLevel))
			if (permitted.kind == RECORD && compiler.languageLevel.supports(Feature.RECORD_PATTERNS)) {
				list.add(patternItem(permitted, name + componentPatterns(permitted), matchLevel))
			}
		}
	}

	/** The types of the unguarded type patterns, which leave nothing of theirs to a later label. */
	private fun coveredTypes(
		task: CompileTask,
		path: TreePath,
		labels: List<CaseLabelTree>,
	): List<TypeMirror> {
		val cases =
			when (val switch = path.leaf) {
				is SwitchTree -> switch.cases
				is SwitchExpressionTree -> switch.cases
				else -> emptyList()
			}
		val trees = Trees.instance(task.task)
		return cases
			.filter { it.guard == null }
			.flatMap { case ->
				case.labels
					.filter { it in labels }
					.mapNotNull { (it as? PatternCaseLabelTree)?.pattern as? BindingPatternTree }
					.mapNotNull { trees.getTypeMirror(TreePath(TreePath(path, case), it.variable.type)) }
			}.map { task.task.types.erasure(it) }
	}

	/** Every type a value of the sealed [type] can have, with the sealed types between them. */
	private fun permittedTypes(type: TypeElement): List<TypeElement> {
		val found = linkedSetOf<TypeElement>()

		fun visit(parent: TypeElement) {
			for (permitted in parent.permittedSubclasses) {
				val element = (permitted as? DeclaredType)?.asElement() as? TypeElement ?: continue
				if (found.add(element)) {
					visit(element)
				}
			}
		}
		visit(type)
		if (found.isNotEmpty() && SEALED in type.modifiers && ABSTRACT !in type.modifiers) {
			found.add(type)
		}
		return found.toList()
	}

	private fun patternItem(
		type: TypeElement,
		pattern: String,
		matchLevel: MatchLevel,
	): CompletionItem =
		JavaCompletionItem().apply {
			ideLabel = pattern
			detail = type.qualifiedName.toString()
			completionKind = kind(type)
			ideSortText = "0$pattern"
			this.matchLevel = matchLevel
			val topLevel = type.outermost()
			val packageName = topLevel.qualifiedName.toString().substringBeforeLast('.', "")
			if (packageName != filePackage && packageName != "java.lang") {
				additionalEditHandler =
					MultipleClassImportEditHandler(setOf(topLevel.qualifiedName.toString()), fileImports, file)
			}
		}

	/** The name of [type] in the code at [path], which needs no qualifier inside the class that declares it. */
	private fun nameAt(
		task: CompileTask,
		path: TreePath,
		type: TypeElement,
	): String {
		val trees = Trees.instance(task.task)
		var classPath: TreePath? = path
		while (classPath != null) {
			if (trees.getElement(classPath) == type.enclosingElement) {
				return type.simpleName.toString()
			}
			classPath = classPath.parentPath
		}
		return EditHelper.printTypeName(type)
	}

	private fun componentPatterns(record: TypeElement): String =
		record.recordComponents.joinToString(prefix = "(", postfix = ")") { component ->
			val type = component.asType()
			val printed = if (type.kind.isPrimitive || type.toString() == "java.lang.String") EditHelper.printType(type) else "var"
			"$printed ${component.simpleName}"
		}

	private fun variableName(type: TypeElement): String {
		val name = type.simpleName.toString().replaceFirstChar { it.lowercaseChar() }
		return if (SourceVersion.isKeyword(name)) name.take(1) else name
	}

	private fun TypeElement.outermost(): TypeElement = (enclosingElement as? TypeElement)?.outermost() ?: this

	private fun completeIdentifier(
		task: CompileTask,
		path: TreePath,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult {
		abortCompletionIfCancelled()
		return IdentifierCompletionProvider(file, cursor, compiler, settings)
			.complete(task, path, partial, endsWithParen)
	}
}
