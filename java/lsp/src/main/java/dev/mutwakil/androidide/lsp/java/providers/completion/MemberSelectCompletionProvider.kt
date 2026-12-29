/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.java.edits.SmartCastEditHandler
import dev.mutwakil.androidide.lsp.java.utils.ScopeHelper
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.MatchLevel
import dev.mutwakil.androidide.lsp.models.MatchLevel.CASE_SENSITIVE_EQUAL
import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import jdkx.lang.model.element.ElementKind.CONSTRUCTOR
import jdkx.lang.model.element.ElementKind.METHOD
import jdkx.lang.model.element.ElementKind.RECORD_COMPONENT
import jdkx.lang.model.element.ExecutableElement
import jdkx.lang.model.element.Modifier.STATIC
import jdkx.lang.model.element.PackageElement
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.type.ArrayType
import jdkx.lang.model.type.DeclaredType
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import jdkx.lang.model.type.TypeVariable
import openjdk.source.tree.MemberSelectTree
import openjdk.source.tree.Scope
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Symbol
import java.nio.file.Path

/**
 * Completions for member select.
 *
 * @author Akash Yadav
 */
class MemberSelectCompletionProvider(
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
		val trees = Trees.instance(task.task)
		val select =
			path.leaf as? MemberSelectTree
				?: run {
					log.error("A member select tree was expected but was {}", path.leaf.javaClass)
					return CompletionResult.EMPTY
				}

		log.info("...complete members of {}", select.expression)

		val exprPath = TreePath(path, select.expression)
		val isStatic = trees.getElement(exprPath) is TypeElement
		val scope = trees.getScope(exprPath)

		abortCompletionIfCancelled()
		val type = trees.getTypeMirror(exprPath)
		// javac has no members to list for a package, and an unknown one comes out as an error type.
		if (trees.getElement(exprPath) is PackageElement || type == null || type.kind == TypeKind.ERROR) {
			val members = completePackageMembers(task, scope, select.expression.toString(), partial)
			if (members.isNotEmpty()) {
				return CompletionResult(members)
			}
		}

		val declared = completeMembers(task, scope, type, isStatic, partial, endsWithParen)
		if (isStatic) {
			return declared
		}
		return withSmartCasts(task, exprPath, scope, declared, partial, endsWithParen)
	}

	/** Adds the members of the types that [expression] was checked to have, which are inserted with a cast. */
	private fun withSmartCasts(
		task: CompileTask,
		expression: TreePath,
		scope: Scope,
		declared: CompletionResult,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult {
		val narrowed = SmartCasts(task).at(expression)
		val source = expression.compilationUnit.sourceFile.getCharContent(true)
		val memberStart = (cursor.toInt() - partial.length).coerceIn(0, source.length)
		if (narrowed.isEmpty() || SmartCastEditHandler.findReceiver(source, memberStart, expression.leaf.toString()) == null) {
			return declared
		}

		val names = declared.items.mapTo(mutableSetOf()) { it.completionKind to it.ideLabel }
		val casted = mutableListOf<CompletionItem>()
		for ((type, replacement) in narrowed) {
			val members = completeMembers(task, scope, type, false, partial, endsWithParen).items
			for (member in members) {
				// `this` and `super` can be selected from the name of a class only.
				if (member.completionKind == CompletionItemKind.KEYWORD || !names.add(member.completionKind to member.ideLabel)) {
					continue
				}
				// Before the members every object has.
				member.ideSortText = "0${member.ideLabel}"
				member.editHandler = SmartCastEditHandler(expression.leaf.toString(), replacement)
				casted += member
			}
		}
		return CompletionResult(casted + declared.items)
	}

	private fun completeMembers(
		task: CompileTask,
		scope: Scope,
		type: TypeMirror?,
		isStatic: Boolean,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult =
		when (type) {
			is ArrayType -> {
				completeArrayMemberSelect(isStatic, partial)
			}

			is TypeVariable -> {
				completeTypeVariableMemberSelect(task, scope, type, isStatic, partial, endsWithParen)
			}

			is DeclaredType -> {
				completeDeclaredTypeMemberSelect(task, scope, type, isStatic, partial, endsWithParen)
			}

			else -> {
				CompletionResult.EMPTY
			}
		}

	/** The packages and classes below [packageName], inserted by name as the code qualifies them. */
	private fun completePackageMembers(
		task: CompileTask,
		scope: Scope,
		packageName: String,
		partial: String,
	): List<CompletionItem> {
		val children =
			try {
				compiler.importPathChildren().ofPackage(packageName).toList()
			} catch (e: ImportCompletionProvider.RequireMemberCompletionException) {
				// It names a class after all, so there is no package to list.
				return emptyList()
			}

		return children.mapNotNull { child ->
			abortCompletionIfCancelled()
			val level = if (partial.isEmpty()) CASE_SENSITIVE_EQUAL else matchLevel(child.name, partial)
			when {
				level == NO_MATCH -> null
				child.isClass && !isAccessibleClass(task, scope, child.qualifiedName) -> null
				child.isClass -> classItem(child.qualifiedName, level)
				else -> packageItem(child.qualifiedName, level)
			}
		}
	}

	/** Whether the code at [scope] may name the class. A class javac cannot load is offered anyway. */
	private fun isAccessibleClass(
		task: CompileTask,
		scope: Scope,
		qualifiedName: String,
	): Boolean {
		val type = task.task.elements.getTypeElement(qualifiedName) ?: return true
		return Trees.instance(task.task).isAccessible(scope, type)
	}

	private fun completeArrayMemberSelect(
		isStatic: Boolean,
		partialName: CharSequence,
	): CompletionResult =
		if (isStatic) {
			abortCompletionIfCancelled()
			CompletionResult.EMPTY
		} else {
			val list = mutableListOf<CompletionItem>()
			list.add(keyword("length", partialName, 100))
			CompletionResult(list)
		}

	private fun completeTypeVariableMemberSelect(
		task: CompileTask,
		scope: Scope,
		type: TypeVariable,
		isStatic: Boolean,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult {
		abortCompletionIfCancelled()
		return when (type.upperBound) {
			is DeclaredType -> {
				completeDeclaredTypeMemberSelect(
					task,
					scope,
					type.upperBound as DeclaredType,
					isStatic,
					partial,
					endsWithParen,
				)
			}

			is TypeVariable -> {
				completeTypeVariableMemberSelect(
					task,
					scope,
					type.upperBound as TypeVariable,
					isStatic,
					partial,
					endsWithParen,
				)
			}

			else -> {
				CompletionResult.EMPTY
			}
		}
	}

	private fun completeDeclaredTypeMemberSelect(
		task: CompileTask,
		scope: Scope,
		type: DeclaredType,
		isStatic: Boolean,
		partial: String,
		endsWithParen: Boolean,
	): CompletionResult {
		val trees = Trees.instance(task.task)
		val typeElement = type.asElement() as TypeElement
		val list = mutableListOf<CompletionItem>()
		val methods = mutableMapOf<String, MutableList<ExecutableElement>>()
		val matchLevels = mutableMapOf<String, MatchLevel>()

		log.debug(
			"DeclaredType {} with members {} in scope: {}",
			typeElement,
			(typeElement as Symbol).members(),
			scope,
		)

		abortCompletionIfCancelled()
		for (member in task.task.elements.getAllMembers(typeElement)) {
			// A record's component comes with a field and an accessor of the same name.
			if (member.kind == CONSTRUCTOR || member.kind == RECORD_COMPONENT) {
				continue
			}
			val matchLevel = matchLevel(member.simpleName, partial)
			if (matchLevel == NO_MATCH) {
				continue
			}

			if (!trees.isAccessible(scope, member, type)) {
				continue
			}

			if (isStatic != member.modifiers.contains(STATIC)) {
				continue
			}

			if (member.kind == METHOD) {
				putMethod((member as ExecutableElement), methods)
				matchLevels.putIfAbsent(member.getSimpleName().toString(), matchLevel)
			} else {
				list.add(item(task, member, matchLevel))
			}
		}

		log.debug("Found {} members along with {} methods", list.size, methods.size)

		abortCompletionIfCancelled()
		for ((key, value) in methods) {
			val matchLevel = matchLevels.getOrDefault(key, NO_MATCH)
			if (matchLevel == NO_MATCH) {
				continue
			}

			list.add(method(task, value, !endsWithParen, matchLevel, partial))
		}

		if (isStatic) {
			list.add(keyword("class", partial, 100))
		}

		if (!isStatic && isEnclosingClass(type, scope)) {
			list.add(keyword("this", partial, 100))
			list.add(keyword("super", partial, 100))
		}

		return CompletionResult(list)
	}

	private fun isEnclosingClass(
		type: DeclaredType,
		start: Scope,
	): Boolean {
		for (s in ScopeHelper.fastScopes(start)) {
			// If we reach a static method, stop looking
			val method = s.enclosingMethod
			if (method != null && method.modifiers.contains(STATIC)) {
				return false
			}

			// If we find the enclosing class
			val thisElement = s.enclosingClass
			if (thisElement != null && thisElement.asType() == type) {
				return true
			}

			// If the enclosing class is static, stop looking
			if (thisElement != null && thisElement.modifiers.contains(STATIC)) {
				return false
			}
		}
		return false
	}
}
