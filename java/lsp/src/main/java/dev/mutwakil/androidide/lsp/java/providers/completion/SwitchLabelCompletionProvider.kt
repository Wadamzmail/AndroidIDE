package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.edits.MultipleClassImportEditHandler
import dev.mutwakil.androidide.lsp.java.models.JavaCompletionItem
import dev.mutwakil.androidide.lsp.java.utils.EditHelper
import dev.mutwakil.androidide.lsp.java.utils.ScopeNames
import dev.mutwakil.androidide.lsp.java.utils.isLocal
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
import jdkx.lang.model.type.IntersectionType
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import jdkx.lang.model.type.TypeVariable
import openjdk.source.tree.BindingPatternTree
import openjdk.source.tree.CaseLabelTree
import openjdk.source.tree.CaseTree
import openjdk.source.tree.ConstantCaseLabelTree
import openjdk.source.tree.DefaultCaseLabelTree
import openjdk.source.tree.ExpressionTree
import openjdk.source.tree.IdentifierTree
import openjdk.source.tree.PatternCaseLabelTree
import openjdk.source.tree.SwitchExpressionTree
import openjdk.source.tree.SwitchTree
import openjdk.source.tree.Tree
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Source.Feature
import openjdk.tools.javac.code.Type
import openjdk.tools.javac.code.Types
import openjdk.tools.javac.tree.JCTree
import openjdk.tools.javac.tree.TreeInfo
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
		var type = Trees.instance(task.task).getTypeMirror(selectorPath)
		// Its enum constants have no simple names in the labels, and its bound's sealed types can be patterns.
		val isTypeVariable = type is TypeVariable
		while (type is TypeVariable) {
			type = type.upperBound
		}
		val otherLabels = labelsWithoutCursor(task, path, cases)
		val defaultLabel = otherLabels.firstOrNull { it is DefaultCaseLabelTree }
		val positions = Trees.instance(task.task).sourcePositions
		val isAfterDefault =
			defaultLabel != null && positions.getStartPosition(path.compilationUnit, defaultLabel) < cursor
		val allowsNull =
			compiler.languageLevel.supports(Feature.PATTERN_SWITCH) &&
				type?.kind?.isPrimitive != true &&
				!isAfterDefault &&
				!hasNull(cases)
		// Neither a primitive nor an array has constants or subtypes to list.
		if (type !is DeclaredType) {
			return completeNames(task, selectorPath, partial, endsWithParen, allowsNull)
		}

		log.info("...complete switch labels of type {}", type)
		val element = type.asElement() as TypeElement
		val list = mutableListOf<CompletionItem>()
		if (compiler.languageLevel.supports(Feature.PATTERN_SWITCH)) {
			val covered = coveredTypes(task, path, otherLabels)
			val selected = task.task.types.erasure(type)
			// Nothing but a constant may follow a default.
			if (!isAfterDefault) {
				val isTotal = defaultLabel != null || covered.any { task.task.types.isSubtype(selected, it) }
				addNullAndDefault(partial, cases, isTotal, list)
				addPatterns(task, path, type, partial, otherLabels, defaultLabel != null, list)
			}
		}

		if (element.kind != ENUM || isTypeVariable) {
			val names = completeNames(task, selectorPath, partial, endsWithParen, allowsNull)
			list.addAll(names.items)
			return CompletionResult(list.distinctBy { it.completionKind to it.ideLabel })
				.apply { isIncomplete = isIncomplete || names.isIncomplete }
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

	private fun hasNull(cases: List<CaseTree>): Boolean =
		cases.flatMap { it.labels }.any { it is ConstantCaseLabelTree && it.constantExpression.kind == Tree.Kind.NULL_LITERAL }

	private fun addNullAndDefault(
		partial: String,
		cases: List<CaseTree>,
		hasDefault: Boolean,
		list: MutableList<CompletionItem>,
	) {
		if (hasNull(cases)) {
			return
		}
		for (label in listOfNotNull("null", "null, default".takeUnless { hasDefault })) {
			val matchLevel = matchLevel(label, partial)
			if (matchLevel != NO_MATCH) {
				list.add(keyword(label, partial, matchLevel).apply { ideSortText = "1$label" })
			}
		}
	}

	/** Patterns for what a sealed [selector] permits, where none of the other [labels] rules them out. */
	private fun addPatterns(
		task: CompileTask,
		path: TreePath,
		selector: DeclaredType,
		partial: String,
		labels: List<CaseLabelTree>,
		hasDefault: Boolean,
		list: MutableList<CompletionItem>,
	) {
		val types = task.task.types
		val trees = Trees.instance(task.task)
		val scope = trees.getScope(path)
		val names = ScopeNames(task, path)
		val castChecker = Types.instance(task.task.context)
		val (earlier, later) = labels.partition { trees.sourcePositions.getStartPosition(path.compilationUnit, it) < cursor }
		val covered = coveredTypes(task, path, earlier)
		val laterTypes = later.mapNotNull(::matchedType).map(types::erasure)
		val laterRecords = later.mapNotNull { ((it as? PatternCaseLabelTree)?.pattern as? JCTree.JCRecordPattern)?.record }
		val bounds = if (selector is IntersectionType) selector.bounds else listOf(selector)
		val sealed = bounds.mapNotNull { (it as? DeclaredType)?.asElement() as? TypeElement }
		for (permitted in sealed.flatMap(::permittedTypes).distinct()) {
			abortCompletionIfCancelled()
			val erased = types.erasure(permitted.asType())
			val matchLevel = matchLevel(permitted.simpleName, partial)
			if (matchLevel == NO_MATCH || covered.any { types.isSubtype(erased, it) }) {
				continue
			}

			// The type arguments of the selector can rule a type out.
			val isInnerOfGeneric = isInnerOfGeneric(permitted)
			val wildcards = if (isInnerOfGeneric) emptyList() else permitted.typeParameters.map { types.getWildcardType(null, null) }
			val candidate =
				when {
					isInnerOfGeneric -> erased
					wildcards.isEmpty() -> permitted.asType()
					else -> types.getDeclaredType(permitted, *wildcards.toTypedArray())
				}
			if (!trees.isAccessible(scope, permitted) || !castChecker.isCastable(selector as Type, candidate as Type)) {
				continue
			}

			val (name, import) = nameAt(task, path, permitted, names) ?: continue
			val typeArguments = if (wildcards.isEmpty()) "" else wildcards.joinToString(prefix = "<", postfix = ">") { "?" }
			// A pattern that every value matches is a default too, and a switch has one. No later label may be left nothing.
			if ((!hasDefault || !types.isSubtype(types.erasure(selector), erased)) && laterTypes.none { types.isSubtype(it, erased) }) {
				list.add(patternItem(permitted, "$name$typeArguments ${names.unusedLocal(variableName(permitted))}", import, matchLevel))
			}
			if (permitted.kind == RECORD &&
				compiler.languageLevel.supports(Feature.RECORD_PATTERNS) &&
				permitted !in laterRecords &&
				!isDeconstructed(task, path, permitted)
			) {
				list.add(patternItem(permitted, name + componentPatterns(task, permitted, names), import, matchLevel))
			}
		}
	}

	/** Whether [type] is an inner class of a generic one, where only the raw type is safe to cast to. */
	private fun isInnerOfGeneric(type: TypeElement): Boolean = (type.asType() as Type).enclosingType.isParameterized

	/** The type of the values that [label] is for. */
	private fun matchedType(label: CaseLabelTree): TypeMirror? {
		val tree =
			when (label) {
				is ConstantCaseLabelTree -> label.constantExpression
				is PatternCaseLabelTree -> label.pattern.let { (it as? BindingPatternTree)?.variable?.type ?: it }
				else -> null
			}
		return (tree as? JCTree)?.type?.takeIf { it.kind == TypeKind.DECLARED || it.kind == TypeKind.TYPEVAR }
	}

	/** Whether another label has a pattern of [record] that matches whatever its components are. */
	private fun isDeconstructed(
		task: CompileTask,
		path: TreePath,
		record: TypeElement,
	): Boolean {
		val types = task.task.types
		val positions = Trees.instance(task.task).sourcePositions
		return casesOf(path)
			.filter { TreeInfo.unguardedCase(it as JCTree.JCCase) }
			.flatMap { it.labels }
			.filter { positions.getEndPosition(path.compilationUnit, it) < cursor }
			.mapNotNull { (it as? PatternCaseLabelTree)?.pattern as? JCTree.JCRecordPattern }
			.any { pattern ->
				pattern.record == record &&
					pattern.nested.size == record.recordComponents.size &&
					pattern.nested.zip(record.recordComponents).all { (nested, component) ->
						val type = types.erasure(component.asType())
						when {
							nested is JCTree.JCRecordPattern -> false
							nested.type == null -> true
							type.kind.isPrimitive -> types.isSameType(type, nested.type)
							else -> types.isSubtype(type, types.erasure(nested.type))
						}
					}
			}
	}

	private fun casesOf(path: TreePath): List<CaseTree> =
		when (val switch = path.leaf) {
			is SwitchTree -> switch.cases
			is SwitchExpressionTree -> switch.cases
			else -> emptyList()
		}

	/** The types of the unguarded type patterns, which leave nothing of theirs to a later label. */
	private fun coveredTypes(
		task: CompileTask,
		path: TreePath,
		labels: List<CaseLabelTree>,
	): List<TypeMirror> {
		val trees = Trees.instance(task.task)
		return casesOf(path)
			// A guard that is always true is none.
			.filter { TreeInfo.unguardedCase(it as JCTree.JCCase) }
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
		import: String?,
		matchLevel: MatchLevel,
	): CompletionItem =
		JavaCompletionItem().apply {
			ideLabel = pattern
			detail = type.qualifiedName.toString()
			completionKind = kind(type)
			ideSortText = "0$pattern"
			this.matchLevel = matchLevel
			if (import != null) {
				additionalEditHandler = MultipleClassImportEditHandler(setOf(import), fileImports, file)
			}
		}

	/**
	 * The name of [type] in the code at [path], which needs no qualifier inside the class that declares it,
	 * and the class to import for it. Null if a local type can't be named, as another has its name.
	 */
	private fun nameAt(
		task: CompileTask,
		path: TreePath,
		type: TypeElement,
		names: ScopeNames,
	): Pair<String, String?>? {
		val qualifiedName = names.qualifiedName(type)
		val trees = Trees.instance(task.task)
		var classPath: TreePath? = path
		while (classPath != null) {
			if (trees.getElement(classPath) == type.enclosingElement && !isInnerOfGeneric(type)) {
				return (if (names.isHidden(type)) qualifiedName else type.simpleName.toString())?.let { it to null }
			}
			classPath = classPath.parentPath
		}
		if (type.isLocal()) {
			return (type.simpleName.toString() to null).takeUnless { names.isHidden(type) || isInnerOfGeneric(type) }
		}
		val topLevel = type.findTopLevelElement()
		if (names.isHidden(topLevel) || names.isTakenInFile(topLevel, fileImports, filePackage)) {
			return qualifiedName?.let { it to null }
		}
		val packageName = topLevel.qualifiedName.toString().substringBeforeLast('.', "")
		val import = topLevel.qualifiedName.toString().takeUnless { packageName == filePackage || packageName == "java.lang" }
		return EditHelper.printTypeName(type) to import
	}

	private fun componentPatterns(
		task: CompileTask,
		record: TypeElement,
		names: ScopeNames,
	): String {
		// A component must not get the new name of an earlier one, nor take the name of a later one.
		val own = record.recordComponents.map { it.simpleName.toString() }
		val used = mutableSetOf<String>()
		return record.recordComponents.joinToString(prefix = "(", postfix = ")") { component ->
			val type = component.asType()
			val printed = if (type.kind.isPrimitive || isPlainString(task, type, names)) EditHelper.printType(type) else "var"
			val name = component.simpleName.toString()
			"$printed ${names.unusedLocal(name, used + (own - name)).also { used += it }}"
		}
	}

	private fun isPlainString(
		task: CompileTask,
		type: TypeMirror,
		names: ScopeNames,
	): Boolean {
		val string = task.task.elements.getTypeElement("java.lang.String")
		return (type as? DeclaredType)?.asElement() == string &&
			!names.isHidden(string) &&
			!names.isTakenInFile(string, fileImports, filePackage)
	}

	private fun variableName(type: TypeElement): String {
		val name = type.simpleName.toString().replaceFirstChar { it.lowercaseChar() }
		return if (SourceVersion.isKeyword(name)) name.take(1) else name
	}

	/** The names that may start a constant, and `null` if a label can be. */
	private fun completeNames(
		task: CompileTask,
		path: TreePath,
		partial: String,
		endsWithParen: Boolean,
		allowsNull: Boolean,
	): CompletionResult {
		abortCompletionIfCancelled()
		val names =
			IdentifierCompletionProvider(file, cursor, compiler, settings)
				.complete(task, path, partial, endsWithParen)
		return CompletionResult(names.items.filter { allowsNull || it.ideLabel != "null" })
			.apply { isIncomplete = names.isIncomplete }
	}
}
