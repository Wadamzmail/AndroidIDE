package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.utils.ScopeNames
import jdkx.lang.model.element.Element
import jdkx.lang.model.element.ElementKind
import jdkx.lang.model.element.Modifier
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.element.VariableElement
import jdkx.lang.model.type.DeclaredType
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import openjdk.source.tree.AnnotatedTypeTree
import openjdk.source.tree.AssignmentTree
import openjdk.source.tree.BinaryTree
import openjdk.source.tree.BindingPatternTree
import openjdk.source.tree.BlockTree
import openjdk.source.tree.BreakTree
import openjdk.source.tree.CaseTree
import openjdk.source.tree.ClassTree
import openjdk.source.tree.CompoundAssignmentTree
import openjdk.source.tree.ConditionalExpressionTree
import openjdk.source.tree.ContinueTree
import openjdk.source.tree.DeconstructionPatternTree
import openjdk.source.tree.DoWhileLoopTree
import openjdk.source.tree.EnhancedForLoopTree
import openjdk.source.tree.ExpressionTree
import openjdk.source.tree.ForLoopTree
import openjdk.source.tree.IdentifierTree
import openjdk.source.tree.IfTree
import openjdk.source.tree.InstanceOfTree
import openjdk.source.tree.LambdaExpressionTree
import openjdk.source.tree.MemberSelectTree
import openjdk.source.tree.MethodInvocationTree
import openjdk.source.tree.MethodTree
import openjdk.source.tree.NewClassTree
import openjdk.source.tree.ParameterizedTypeTree
import openjdk.source.tree.ParenthesizedTree
import openjdk.source.tree.PatternCaseLabelTree
import openjdk.source.tree.ReturnTree
import openjdk.source.tree.StatementTree
import openjdk.source.tree.StringTemplateTree
import openjdk.source.tree.SwitchExpressionTree
import openjdk.source.tree.SwitchTree
import openjdk.source.tree.ThrowTree
import openjdk.source.tree.Tree
import openjdk.source.tree.TryTree
import openjdk.source.tree.UnaryTree
import openjdk.source.tree.VariableTree
import openjdk.source.tree.WhileLoopTree
import openjdk.source.util.TreePath
import openjdk.source.util.TreePathScanner
import openjdk.source.util.Trees

/**
 * The types the code before an expression has checked it to have: `s` is a `String` in
 * `if (s instanceof String) { s. }`, though it is declared as an `Object`.
 */
internal class SmartCasts(
	private val task: CompileTask,
) {
	/** A checked type, and what to write in place of the expression to have it: a pattern's variable or a cast. */
	data class Narrowed(
		val type: DeclaredType,
		val replacement: String,
	)

	private val trees = Trees.instance(task.task)

	/** What is known of the expression at [path], a local, a parameter or a field, closest check first. */
	fun at(path: TreePath): List<Narrowed> {
		val expression = path.leaf as? ExpressionTree ?: return emptyList()
		val element = trees.getElement(path)?.takeIf { it.kind in VARIABLES } ?: return emptyList()
		val chain = chain(path) ?: return emptyList()
		return Search(path, expression.toString(), element, chain).run()
	}

	/** What each name in [path] is, last one first. Null if there is anything but names, such as a call. */
	private fun chain(path: TreePath): List<Element?>? {
		val found = mutableListOf<Element?>()
		var current = path
		while (true) {
			found += trees.getElement(current)
			val leaf = current.leaf
			if (leaf is IdentifierTree) return found
			if (leaf !is MemberSelectTree) return null
			current = TreePath(current, leaf.expression)
		}
	}

	private inner class Search(
		private val target: TreePath,
		private val text: String,
		private val element: Element,
		private val chain: List<Element?>,
	) {
		private val variables = chain.filterNotNull().filterTo(mutableSetOf()) { it.kind in VARIABLES }
		private val root = target.compilationUnit
		private val positions = trees.sourcePositions
		private val cursor = positions.getStartPosition(root, target.leaf)
		private val found = mutableListOf<Narrowed>()
		private val names by lazy { ScopeNames(task, target) }

		// Where a loop around the cursor ends: what it assigns further down has happened on the next round.
		private var assignedUntil = cursor

		fun run(): List<Narrowed> {
			var path = target
			while (true) {
				val parent = path.parentPath ?: break
				if (parent.leaf is MethodTree || !visit(parent, path.leaf)) {
					break
				}
				path = parent
			}
			return found.distinctBy { it.type.toString() }
		}

		/** Adds what [parent] checked before it runs [child]. False if nothing further out holds here. */
		private fun visit(
			parent: TreePath,
			child: Tree,
		): Boolean {
			when (val tree = parent.leaf) {
				is IfTree -> {
					when {
						child === tree.thenStatement -> add(parent, tree.condition, true)
						child === tree.elseStatement -> add(parent, tree.condition, false)
					}
				}

				is ConditionalExpressionTree -> {
					when {
						child === tree.trueExpression -> add(parent, tree.condition, true)
						child === tree.falseExpression -> add(parent, tree.condition, false)
					}
				}

				is BinaryTree -> {
					if (child === tree.rightOperand && tree.kind in LOGICAL) {
						add(parent, tree.leftOperand, tree.kind == Tree.Kind.CONDITIONAL_AND)
					}
				}

				is WhileLoopTree -> {
					if (child === tree.statement) add(parent, tree.condition, true)
					enterLoop(tree)
				}

				is ForLoopTree -> {
					if (child === tree.statement) tree.condition?.let { add(parent, it, true) }
					enterLoop(tree)
				}

				is DoWhileLoopTree, is EnhancedForLoopTree -> {
					enterLoop(tree)
				}

				is BlockTree -> {
					addEarlyExits(parent, tree.statements, child)
				}

				is CaseTree -> {
					addPattern(parent, tree, child)
					addEarlyExits(parent, tree.statements.orEmpty(), child)
				}

				// It may run after the variable has changed.
				is LambdaExpressionTree -> {
					return isNeverReassigned()
				}

				is ClassTree -> {
					return isNeverReassigned() && !isMemberOf(parent)
				}
			}
			return true
		}

		/** Whether the name is a field that the class at [path] has too, and so is another object's inside it. */
		private fun isMemberOf(path: TreePath): Boolean {
			val first = chain.last() ?: return false
			val owner = first.enclosingElement as? TypeElement ?: return false
			if (first.kind != ElementKind.FIELD || Modifier.STATIC in first.modifiers) return false
			val inner = trees.getElement(path) as? TypeElement ?: return true
			val types = task.task.types
			return types.isSubtype(types.erasure(inner.asType()), types.erasure(owner.asType()))
		}

		private fun enterLoop(loop: Tree) {
			assignedUntil = maxOf(assignedUntil, positions.getEndPosition(root, loop))
		}

		/** `if (!(o instanceof String)) return;` leaves a `String` to the statements after it. */
		private fun addEarlyExits(
			parent: TreePath,
			statements: List<StatementTree>,
			child: Tree,
		) {
			for (statement in statements.takeWhile { it !== child }.asReversed()) {
				if (statement !is IfTree) continue
				val path = TreePath(parent, statement)
				if (exits(statement.thenStatement)) {
					add(path, statement.condition, false)
				} else if (statement.elseStatement?.let(::exits) == true) {
					add(path, statement.condition, true)
				}
			}
		}

		private fun exits(statement: StatementTree): Boolean =
			when (statement) {
				is ReturnTree, is ThrowTree, is BreakTree, is ContinueTree -> true
				is BlockTree -> statement.statements.lastOrNull()?.let(::exits) == true
				is IfTree -> exits(statement.thenStatement) && statement.elseStatement?.let(::exits) == true
				else -> false
			}

		/** In `case String s ->`, the selector is what the pattern matched. */
		private fun addPattern(
			parent: TreePath,
			case: CaseTree,
			child: Tree,
		) {
			if (child in case.labels) return
			val selector =
				when (val switch = parent.parentPath.leaf) {
					is SwitchTree -> switch.expression
					is SwitchExpressionTree -> switch.expression
					else -> return
				}
			val pattern = (case.labels.singleOrNull() as? PatternCaseLabelTree)?.pattern as? BindingPatternTree ?: return
			if (isTarget(TreePath(parent.parentPath, selector))) {
				val patternPath = TreePath(TreePath(parent, case.labels.single()), pattern)
				addType(TreePath(TreePath(patternPath, pattern.variable), pattern.variable.type), pattern.variable, pattern)
			}
		}

		/** Adds what [condition] says of the target when it is [value]. */
		private fun add(
			parent: TreePath,
			condition: ExpressionTree,
			value: Boolean,
		) {
			val path = TreePath(parent, condition)
			when (condition) {
				is ParenthesizedTree -> {
					add(path, condition.expression, value)
				}

				is UnaryTree -> {
					if (condition.kind == Tree.Kind.LOGICAL_COMPLEMENT) add(path, condition.expression, !value)
				}

				is BinaryTree -> {
					when (condition.kind) {
						Tree.Kind.CONDITIONAL_AND, Tree.Kind.CONDITIONAL_OR -> {
							// Both sides of `a && b` are true, but which side of `a || b` is, nobody knows.
							if (value == (condition.kind == Tree.Kind.CONDITIONAL_AND)) {
								add(path, condition.leftOperand, value)
								add(path, condition.rightOperand, value)
							}
						}

						Tree.Kind.EQUAL_TO -> {
							if (value) addClassComparison(path, condition)
						}

						Tree.Kind.NOT_EQUAL_TO -> {
							if (!value) addClassComparison(path, condition)
						}

						else -> {}
					}
				}

				is InstanceOfTree -> {
					if (!value || !isTarget(TreePath(path, condition.expression))) return
					val binding = condition.pattern as? BindingPatternTree
					when {
						binding != null -> addType(TreePath(TreePath(TreePath(path, binding), binding.variable), binding.variable.type), binding.variable, condition)
						condition.pattern == null -> addType(TreePath(path, condition.type), null, condition)
					}
				}

				else -> {}
			}
		}

		/** `o.getClass() == String.class` */
		private fun addClassComparison(
			path: TreePath,
			comparison: BinaryTree,
		) {
			val sides = listOf(comparison.leftOperand, comparison.rightOperand)
			for ((call, literal) in listOf(sides, sides.reversed())) {
				val method = (call as? MethodInvocationTree)?.methodSelect as? MemberSelectTree ?: continue
				if (literal !is MemberSelectTree || !literal.identifier.contentEquals("class")) continue
				if (method.identifier.contentEquals("getClass") && call.arguments.isEmpty() && isTarget(TreePath(path, method.expression))) {
					addType(TreePath(path, literal.expression), null, comparison)
				}
			}
		}

		private fun addType(
			typePath: TreePath,
			variable: VariableTree?,
			check: Tree,
		) {
			val type = trees.getTypeMirror(typePath) as? DeclaredType ?: return
			val declared = trees.getTypeMirror(target)
			if (declared != null && task.task.types.isSubtype(declared, type)) return
			val checked = positions.getEndPosition(root, check)
			if (isAssigned(variables, checked, assignedUntil) || mayBeChangedByCall(checked)) return
			val replacement =
				variable?.let { usableName(typePath.parentPath, it, check) }
					?: castName(typePath)?.let { "(($it) $text)" }
					?: return
			found += Narrowed(type, replacement)
		}

		/** The name of a pattern's [variable], if at the cursor it still is what the pattern matched. */
		private fun usableName(
			path: TreePath,
			variable: VariableTree,
			check: Tree,
		): String? {
			// A pattern without a name matches, but has nothing to select from.
			val name = variable.name.toString().takeIf { it.isNotEmpty() && it != "_" } ?: return null
			val matched = trees.getElement(path) ?: return null
			return name.takeIf { names.isVisible(matched) && !isAssigned(setOf(matched), positions.getEndPosition(root, check), assignedUntil) }
		}

		/** How to write the type at [typePath] at the cursor, where another type may have its name. Null if it can't be. */
		private fun castName(typePath: TreePath): String? {
			var first = typePath
			while (true) {
				val inner =
					when (val leaf = first.leaf) {
						is MemberSelectTree -> leaf.expression
						is ParameterizedTypeTree -> leaf.type
						is AnnotatedTypeTree -> leaf.underlyingType
						else -> break
					}
				first = TreePath(first, inner)
			}
			val element = trees.getElement(first)
			if (element == null || !names.isHidden(element)) {
				return typePath.leaf.toString()
			}
			val type = trees.getElement(typePath) as? TypeElement
			return type?.let(names::qualifiedName)
		}

		private fun isTarget(path: TreePath): Boolean {
			var inner = path
			while (true) {
				val parenthesized = inner.leaf as? ParenthesizedTree ?: break
				inner = TreePath(inner, parenthesized.expression)
			}
			return inner.leaf.toString() == text && chain(inner) == chain
		}

		private fun isNeverReassigned(): Boolean =
			variables.none(::isAssignedElsewhere) &&
				!isAssigned(variables.filterTo(mutableSetOf()) { Modifier.FINAL !in it.modifiers }) { true }

		/** Whether [variable] is a field that code in another file, which is not seen here, can assign. */
		private fun isAssignedElsewhere(variable: Element): Boolean =
			variable.kind == ElementKind.FIELD &&
				Modifier.FINAL !in variable.modifiers &&
				(Modifier.PRIVATE !in variable.modifiers || trees.getPath(variable)?.compilationUnit != root)

		/**
		 * Whether code from [start] to the cursor calls a method that may assign one of the fields. A private
		 * field that is only assigned while constructing its object keeps its value.
		 */
		private fun mayBeChangedByCall(start: Long): Boolean {
			val fields = variables.filter { it.kind == ElementKind.FIELD && Modifier.FINAL !in it.modifiers }
			if (fields.isEmpty()) return false

			var called = false
			var assigned = fields.any(::isAssignedElsewhere)
			object : TreePathScanner<Unit, Unit>() {
				override fun visitMethodInvocation(
					node: MethodInvocationTree,
					p: Unit?,
				) {
					checkCall(node)
					super.visitMethodInvocation(node, p)
				}

				override fun visitNewClass(
					node: NewClassTree,
					p: Unit?,
				) {
					checkCall(node)
					super.visitNewClass(node, p)
				}

				/** Leaving the block closes the resources. */
				override fun visitTry(
					node: TryTree,
					p: Unit?,
				) {
					if (node.resources.isNotEmpty()) checkCall(node.block)
					super.visitTry(node, p)
				}

				/** Anything but an array is iterated by calls. */
				override fun visitEnhancedForLoop(
					node: EnhancedForLoopTree,
					p: Unit?,
				) {
					if (typeOf(node.expression)?.kind != TypeKind.ARRAY) checkCall(node.expression)
					super.visitEnhancedForLoop(node, p)
				}

				/** A record pattern calls the accessors. */
				override fun visitDeconstructionPattern(
					node: DeconstructionPatternTree,
					p: Unit?,
				) {
					checkCall(node)
					super.visitDeconstructionPattern(node, p)
				}

				/** A string template calls its processor. */
				override fun visitStringTemplate(
					node: StringTemplateTree,
					p: Unit?,
				) {
					checkCall(node)
					super.visitStringTemplate(node, p)
				}

				/** Adding an object to a string calls its `toString()`. */
				override fun visitBinary(
					node: BinaryTree,
					p: Unit?,
				) {
					if (node.kind == Tree.Kind.PLUS && (hasOwnToString(node.leftOperand) || hasOwnToString(node.rightOperand))) checkCall(node)
					super.visitBinary(node, p)
				}

				private fun hasOwnToString(operand: ExpressionTree): Boolean {
					val type = typeOf(operand) ?: return false
					if (type.kind == TypeKind.TYPEVAR || type.kind == TypeKind.INTERSECTION) return true
					val element = (type as? DeclaredType)?.asElement() as? TypeElement ?: return false
					// Strings and boxed numbers do nothing else.
					return !(Modifier.FINAL in element.modifiers && element.qualifiedName.startsWith("java.lang."))
				}

				private fun typeOf(expression: ExpressionTree): TypeMirror? = trees.getTypeMirror(TreePath(currentPath, expression))

				/** [tree], in the current path, makes a call when it has run. */
				private fun checkCall(tree: Tree) {
					called = called || (hasRun(tree, start, assignedUntil) && !isDeferred(currentPath))
				}

				override fun visitIdentifier(
					node: IdentifierTree,
					p: Unit?,
				) {
					checkInitialization(node)
					super.visitIdentifier(node, p)
				}

				override fun visitMemberSelect(
					node: MemberSelectTree,
					p: Unit?,
				) {
					checkInitialization(node)
					super.visitMemberSelect(node, p)
				}

				/** The first use of a class's static field runs its static initializers. */
				private fun checkInitialization(node: ExpressionTree) {
					if (called || !hasRun(node, start, assignedUntil) || isDeferred(currentPath)) return
					val field = trees.getElement(currentPath) as? VariableElement ?: return
					val isStatic = field.kind == ElementKind.ENUM_CONSTANT || (field.kind == ElementKind.FIELD && Modifier.STATIC in field.modifiers)
					// A constant is copied to where it is used, and the class of the cursor is initialized. Those around it may not be.
					if (isStatic && field.constantValue == null && classAround(target) != field.enclosingElement) {
						called = true
					}
				}

				override fun visitAssignment(
					node: AssignmentTree,
					p: Unit?,
				) {
					check(node.variable)
					super.visitAssignment(node, p)
				}

				override fun visitCompoundAssignment(
					node: CompoundAssignmentTree,
					p: Unit?,
				) {
					if (node.kind == Tree.Kind.PLUS_ASSIGNMENT && hasOwnToString(node.expression)) checkCall(node)
					check(node.variable)
					super.visitCompoundAssignment(node, p)
				}

				private fun check(variable: ExpressionTree) {
					val field = trees.getElement(TreePath(currentPath, variable))
					if (field in fields && !constructs(currentPath, variable, field!!)) {
						assigned = true
					}
				}

				/** Whether [variable], assigned at [path], is a [field] of the object whose constructor this is. */
				private fun constructs(
					path: TreePath,
					variable: ExpressionTree,
					field: Element,
				): Boolean {
					val method = path.firstOrNull { it is MethodTree || it is LambdaExpressionTree || it is ClassTree }
					if (method !is MethodTree || !method.name.contentEquals("<init>")) return false
					if (Modifier.STATIC in field.modifiers) return false
					val isOwn =
						variable is IdentifierTree ||
							(variable is MemberSelectTree && variable.expression.let { it is IdentifierTree && it.name.contentEquals("this") })
					// An inner class writes to the object around it by a simple name too.
					return isOwn && classAround(path) == field.enclosingElement
				}
			}.scan(root, null)
			return called && assigned
		}

		/** Whether [path] is in a lambda or class around it that the cursor is not in, so that it runs on a later call. */
		private fun isDeferred(path: TreePath): Boolean =
			isInUncalledLambda(path) || path.any { it is ClassTree && !hasCursor(it) }

		private fun isInUncalledLambda(path: TreePath): Boolean = path.any { it is LambdaExpressionTree && !hasCursor(it) }

		private fun hasCursor(tree: Tree): Boolean =
			cursor in positions.getStartPosition(root, tree)..positions.getEndPosition(root, tree)

		private fun classAround(path: TreePath): Element? =
			generateSequence(path) { it.parentPath }.firstOrNull { it.leaf is ClassTree }?.let(trees::getElement)

		/**
		 * Whether [tree], in the code from [start] to [end], has run at the cursor. What the cursor is in has
		 * not, as `s = s.trim()` assigns last, unless a loop has been through it.
		 */
		private fun hasRun(
			tree: Tree,
			start: Long,
			end: Long,
		): Boolean =
			positions.getStartPosition(root, tree) in start until end &&
				(end > cursor || positions.getEndPosition(root, tree) <= cursor)

		/** Whether any of [variables] has been assigned in the code from [start] to [end]. */
		private fun isAssigned(
			variables: Set<Element>,
			start: Long,
			end: Long,
		): Boolean =
			// If a lambda has been called, that is a call that may assign.
			isAssigned(variables) { hasRun(it.leaf, start, end) && !isInUncalledLambda(it) }

		/** Whether an assignment to one of [variables] is among those that [counts]. */
		private fun isAssigned(
			variables: Set<Element>,
			counts: (TreePath) -> Boolean,
		): Boolean {
			var assigned = false
			object : TreePathScanner<Unit, Unit>() {
				override fun visitAssignment(
					node: AssignmentTree,
					p: Unit?,
				) {
					check(node.variable)
					super.visitAssignment(node, p)
				}

				override fun visitCompoundAssignment(
					node: CompoundAssignmentTree,
					p: Unit?,
				) {
					check(node.variable)
					super.visitCompoundAssignment(node, p)
				}

				private fun check(variable: ExpressionTree) {
					if (counts(currentPath) && trees.getElement(TreePath(currentPath, variable)) in variables) {
						assigned = true
					}
				}
			}.scan(root, null)
			return assigned
		}
	}

	private companion object {
		val LOGICAL = setOf(Tree.Kind.CONDITIONAL_AND, Tree.Kind.CONDITIONAL_OR)

		val VARIABLES =
			setOf(
				ElementKind.LOCAL_VARIABLE,
				ElementKind.PARAMETER,
				ElementKind.FIELD,
				ElementKind.EXCEPTION_PARAMETER,
				ElementKind.RESOURCE_VARIABLE,
				ElementKind.BINDING_VARIABLE,
			)
	}
}
