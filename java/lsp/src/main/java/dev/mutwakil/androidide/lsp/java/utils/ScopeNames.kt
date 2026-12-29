package dev.mutwakil.androidide.lsp.java.utils

import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import jdkx.lang.model.element.Element
import jdkx.lang.model.element.NestingKind
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.element.TypeParameterElement
import jdkx.lang.model.element.VariableElement
import openjdk.source.tree.Scope
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Symbol.VarSymbol

/** Whether this is a class in a method, or a member of one: it has no name elsewhere. */
internal fun TypeElement.isLocal(): Boolean =
	generateSequence(this) { it.enclosingElement as? TypeElement }
		.any { it.nestingKind == NestingKind.LOCAL || it.nestingKind == NestingKind.ANONYMOUS }

/** What the simple names at a place in the code stand for. */
internal class ScopeNames(
	private val task: CompileTask,
	path: TreePath,
) {
	private val scope: Scope? = Trees.instance(task.task).getScope(path)

	/** Whether [variable] is what its name stands for. */
	fun isVisible(variable: Element): Boolean {
		val found = find(variable.simpleName.toString()) { it is VariableElement }
		// javac attributes a copy of the method to make a scope, so its variables are others at the same place.
		return found is VarSymbol && variable is VarSymbol && found.kind == variable.kind && found.pos == variable.pos
	}

	/** Whether the simple name of [type], a type or type parameter, stands for another one that hides it. */
	fun isHidden(type: Element): Boolean {
		val found = declaredType(type.simpleName.toString()) ?: return false
		// Local classes are copies too. One can't hide another in the same method.
		return found != type && !(found is TypeElement && type is TypeElement && found.isLocal() && type.isLocal())
	}

	/** The full name of [type], or null if it has none or something in scope has the name it starts with. */
	fun qualifiedName(type: TypeElement): String? {
		if (type.isLocal()) return null
		val name = type.qualifiedName.toString()
		val first = find(name.substringBefore('.')) { it is VariableElement || it is TypeElement || it is TypeParameterElement }
		// A class without a package starts its own name.
		return name.takeIf { first == null || generateSequence<Element>(type) { it.enclosingElement }.any { it == first } }
	}

	/** Whether the file or its package gives the simple name of the top-level [type] to another one. */
	fun isTakenInFile(
		type: TypeElement,
		imports: Set<String>,
		packageName: String,
	): Boolean {
		val name = type.simpleName.toString()
		val qualifiedName = type.qualifiedName.toString()
		if (qualifiedName in imports) return false
		val inPackage = task.task.elements.getTypeElement(if (packageName.isEmpty()) name else "$packageName.$name")
		return imports.any { it.substringAfterLast('.') == name } || (inPackage != null && inPackage != type)
	}

	/** The type that a declaration around the code gives [name] to. Null if it is imported or in the package. */
	private fun declaredType(name: String): Element? =
		find(name, untilTopLevel = true) { it is TypeElement || it is TypeParameterElement }

	/** [name], or [name] with a number where it is in [reserved] or the code has a local variable of that name. */
	fun unusedLocal(
		name: String,
		reserved: Set<String> = emptySet(),
	): String {
		// A local class starts a scope of its own, whose names may hide those around it.
		val taken = scope?.localElements?.mapTo(mutableSetOf()) { it.simpleName.toString() }.orEmpty() + reserved
		if (name !in taken) return name
		return generateSequence(1) { it + 1 }.map { "$name$it" }.first { it !in taken }
	}

	private fun find(
		name: String,
		untilTopLevel: Boolean = false,
		matches: (Element) -> Boolean,
	): Element? {
		var current = scope
		while (current != null) {
			val enclosing = current.enclosingClass
			if (enclosing == null && untilTopLevel) {
				return null
			}
			val candidates =
				current.localElements.asSequence() +
					sequence {
						if (enclosing != null) {
							yieldAll(task.task.elements.getAllMembers(enclosing))
							yield(enclosing)
						}
					}
			candidates.firstOrNull { it.simpleName.contentEquals(name) && matches(it) }?.let { return it }
			current = current.enclosingScope
		}
		return null
	}
}
