package dev.mutwakil.androidide.lsp.kotlin.actions

import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.get
import dev.mutwakil.androidide.actions.requireEditor
import dev.mutwakil.androidide.actions.requireFile
import dev.mutwakil.androidide.lsp.kotlin.KotlinLanguageServer
import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPriority
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.isAnalysisCancellation
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.retryingOnPreemption
import dev.mutwakil.androidide.lsp.kotlin.utils.detectIndentUnit
import dev.mutwakil.androidide.lsp.kotlin.utils.insertImport
import dev.mutwakil.androidide.lsp.kotlin.utils.leadingIndentAt
import dev.mutwakil.androidide.lsp.kotlin.utils.toRange
import dev.mutwakil.androidide.lsp.models.CodeActionItem
import dev.mutwakil.androidide.lsp.models.CodeActionKind
import dev.mutwakil.androidide.lsp.models.Command
import dev.mutwakil.androidide.lsp.models.DocumentChange
import dev.mutwakil.androidide.lsp.models.TextEdit
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.tasks.createJobCancelChecker
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaIdeApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.diagnostics.WhenMissingCase
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import org.jetbrains.kotlin.renderer.render
import java.nio.file.Path

/** Adds a branch for every case the `when` around the caret does not cover yet. */
class AddWhenBranchesAction : BaseKotlinCodeAction() {
	companion object {
		const val ID = "ide.editor.lsp.kt.addWhenBranches"
	}

	// Visible on any Kotlin file and does nothing on a complete `when`, for the reason ImplementMembersAction gives.
	override var titleTextRes: Int = R.string.action_add_when_branches
	override val id: String = ID
	override var label: String = ""

	override suspend fun execAction(data: ActionData): List<TextEdit> {
		val server = data.get<KotlinLanguageServer>() ?: return emptyList()
		val path = data.requireFile().toPath()
		val env = server.compilationEnvironmentFor(path) ?: return emptyList()
		return computeEdits(env, path, data.requireEditor().cursor.left, createJobCancelChecker())
	}

	/**
	 * The edits for the innermost incomplete `when` around [offset], last in the file first, since they are
	 * applied one by one. Empty on any failure: nothing catches an exception thrown from an action.
	 */
	@OptIn(KaIdeApi::class) // computeMissingCases: the diagnostic with the same list skips a `when` used as a statement on an open type.
	internal fun computeEdits(
		env: AbstractCompilationEnvironment,
		path: Path,
		offset: Int,
		cancelChecker: ICancelChecker,
	): List<TextEdit> =
		runCatching {
			retryingOnPreemption(cancelChecker, "Add when branches for $path") { checker ->
				env.ktSymbolIndex.withLiveKtFile(path) { live ->
					// Checked again below: the edits must fit the text that is in the editor when they are applied.
					if (live.isStale) return@withLiveKtFile emptyList()
					live
						.read { ktFile ->
							val candidates = whenExpressionsAround(ktFile, offset)
							if (candidates.isEmpty()) return@read emptyList()
							live.analyzing(AnalysisPriority.COMMAND, checker) {
								candidates.firstNotNullOfOrNull { whenExpression ->
									val missing = whenExpression.computeMissingCases()
									if (missing.isEmpty()) null else branchEdits(ktFile, whenExpression, missing)
								}
							}.orEmpty()
						}.takeUnless { live.isStale }
				}
			}.orEmpty()
		}.getOrElse { e ->
			if (e.isAnalysisCancellation()) {
				logger.debug("Adding when branches in {} was cancelled", path, e)
			} else {
				logger.warn("Failed to add when branches in {}", path, e)
			}
			emptyList()
		}

	override fun postExec(
		data: ActionData,
		result: Any,
	) {
		super.postExec(data, result)
		val edits = (result as? List<*>)?.filterIsInstance<TextEdit>().orEmpty()
		if (edits.isEmpty()) return
		val client = data.languageClient ?: return
		client.performCodeAction(
			CodeActionItem(
				title = label,
				changes = listOf(DocumentChange(file = data.requireFile().toPath(), edits = edits)),
				kind = CodeActionKind.QuickFix,
				command = Command("", ""),
			),
		)
	}
}

/** Innermost first. Those with an `else` are complete, and those without braces have no place for a branch. */
private fun whenExpressionsAround(
	file: KtFile,
	offset: Int,
): List<KtWhenExpression> =
	listOfNotNull(file.findElementAt(offset), if (offset > 0) file.findElementAt(offset - 1) else null)
		.flatMap { leaf -> leaf.parentsWithSelf.filterIsInstance<KtWhenExpression>() }
		.distinct()
		.sortedByDescending { it.textRange.startOffset }
		.filter { it.closeBrace != null && it.openBrace != null && it.elseExpression == null && it.entries.none { entry -> entry.isElse } }

@OptIn(KaExperimentalApi::class)
private fun KaSession.branchEdits(
	file: KtFile,
	whenExpression: KtWhenExpression,
	missing: List<WhenMissingCase>,
): List<TextEdit> {
	val closeBrace = whenExpression.closeBrace ?: return emptyList()
	val scopeContext = file.scopeContext(whenExpression)
	// Declared nearer than the file: locals, parameters, and members, inherited ones too.
	val nearer =
		scopeContext.compositeScope {
			it is KaScopeKind.LocalScope || it is KaScopeKind.TypeScope || it is KaScopeKind.StaticMemberScope ||
				it is KaScopeKind.TypeParameterScope
		}
	// Where a name from a star import or a default one can clash with another, or lose to it.
	val fartherScope =
		scopeContext.compositeScope { it is KaScopeKind.PackageMemberScope || it is KaScopeKind.ExplicitStarImportingScope }
	val hasRival = { name: Name, fqName: FqName, isType: Boolean ->
		fartherScope.classifiers(name).any { (it as? KaClassLikeSymbol)?.classId?.asSingleFqName() != fqName } ||
			(!isType && fartherScope.callables(name).any { it is KaVariableSymbol && it.callableId?.asSingleFqName() != fqName })
	}
	val names =
		CaseNames(file, hasRival) { name, fqName, isType ->
			(!isType && nearer.callables(name).any()) ||
				nearer.classifiers(name).any { (it as? KaClassLikeSymbol)?.classId?.asSingleFqName() != fqName }
		}
	val conditions = missing.map { conditionOf(it, names) }
	// `else` covers the rest too, so naming some cases beside it would only be noise.
	val needsElse = null in conditions
	val branches = if (needsElse) listOf("else") else conditions.filterNotNull().distinct()

	val text = file.text
	val indent = leadingIndentAt(text, whenExpression.textRange.startOffset)
	val branchIndent =
		whenExpression.entries
			.firstOrNull()
			?.textRange
			?.startOffset
			?.takeIf { start -> text.substring(text.lastIndexOf('\n', start - 1) + 1, start).isBlank() }
			?.let { leadingIndentAt(text, it) }
			?: (indent + detectIndentUnit(text))
	val newText = branches.joinToString("", prefix = "\n", postfix = indent) { "$branchIndent$it -> TODO()\n" }

	val gap = closeBrace.prevSibling as? PsiWhiteSpace
	val start = gap?.textRange?.startOffset ?: closeBrace.textRange.startOffset
	val branchEdit = TextEdit(TextRange(start, closeBrace.textRange.startOffset).toRange(file), newText)
	val imports = names.imports.takeUnless { needsElse }.orEmpty().flatMap { insertImport(file, it) }.sortedByDescending { it.range.start.index }
	return (listOf(branchEdit) + imports).takeIf { edits -> edits.none { it.range == Range.NONE } }.orEmpty()
}

/** The condition that covers [case], or null when only `else` does. */
private fun conditionOf(
	case: WhenMissingCase,
	names: CaseNames,
): String? =
	when (case) {
		is WhenMissingCase.EnumCheckIsMissing -> {
			val enum = case.callableId.classId ?: return null
			names.shorten(enum.packageFqName, enum.relativeClassName.child(case.callableId.callableName))
		}

		is WhenMissingCase.IsTypeCheckIsMissing -> {
			// After `is` only types count: a parameter with the name of the class does not hide it there.
			val name =
				names.shorten(case.classId.packageFqName, case.classId.relativeClassName, isType = !case.isSingleton) ?: return null
			val typeArguments =
				if (case.ownTypeParametersCount == 0) "" else List(case.ownTypeParametersCount) { "*" }.joinToString(", ", "<", ">")
			if (case.isSingleton) name else "is $name$typeArguments"
		}

		is WhenMissingCase.BooleanIsMissing, WhenMissingCase.NullIsMissing -> case.branchConditionText

		else -> null
	}

/** Writes names as short as the imports of [file] allow, and collects the [imports] that takes. */
private class CaseNames(
	private val file: KtFile,
	/** Whether the package or a star import has something else with that name. */
	private val hasRival: (name: Name, fqName: FqName, isType: Boolean) -> Boolean,
	/** Whether something other than the given declaration has its name where the branches go, for a type or a value. */
	private val isShadowed: (name: Name, fqName: FqName, isType: Boolean) -> Boolean,
) {
	val imports = linkedSetOf<String>()

	private val explicitImports =
		file.importDirectives
			.filterNot { it.isAllUnder }
			.mapNotNull { directive -> directive.importedFqName?.let { it to (directive.importedName ?: it.shortName()) } }
	private val starImports = file.importDirectives.filter { it.isAllUnder }.mapNotNullTo(HashSet()) { it.importedFqName }
	private val declared = file.declarations.mapNotNullTo(HashSet()) { it.name }

	/** Null when something hides even the full name. */
	fun shorten(
		packageName: FqName,
		relativeName: FqName,
		isType: Boolean = false,
	): String? {
		val segments = relativeName.pathSegments()
		// The innermost name in scope: `A` when `State.A` itself is imported, else `State.A`.
		for (count in segments.size downTo 1) {
			val prefix = segments.take(count).fold(packageName, FqName::child)
			val name = nameInScope(prefix, isTopLevel = count == 1, isType) ?: continue
			return renderPath(listOf(name) + segments.drop(count))
		}
		val outermost = segments.first()
		// The last one: its import has an alias that is hidden here, and no second import is added for it.
		if (outermost.asString() in declared || explicitImports.any { it.second == outermost } ||
			isShadowed(outermost, packageName.child(outermost), isType) ||
			explicitImports.any { it.first == packageName.child(outermost) }
		) {
			val root = packageName.pathSegments().firstOrNull() ?: return null
			val isRootHidden =
				root.asString() in declared || explicitImports.any { it.second == root } ||
					isShadowed(root, FqName.topLevel(root), isType) || hasRival(root, FqName.topLevel(root), isType)
			return if (isRootHidden) null else renderPath(packageName.pathSegments() + segments)
		}
		imports += packageName.child(outermost).asString()
		return renderPath(segments)
	}

	private fun nameInScope(
		fqName: FqName,
		isTopLevel: Boolean,
		isType: Boolean,
	): Name? {
		explicitImports.firstOrNull { it.first == fqName }?.let { (_, name) -> return name.takeUnless { isShadowed(it, fqName, isType) } }
		val name = fqName.shortName()
		// Something else has the name, and wins over a star import and the package.
		if (explicitImports.any { it.second == name } || isShadowed(name, fqName, isType)) return null
		val parent = fqName.parent()
		if (isTopLevel && parent == file.packageFqName) return name
		if (name.asString() in declared || hasRival(name, fqName, isType)) return null
		return name.takeIf { parent in starImports || (isTopLevel && parent.asString() in DEFAULT_PACKAGES) }
	}

	private fun renderPath(names: List<Name>) = names.joinToString(".") { it.render() }

	private companion object {
		/** Those of the packages every Kotlin file imports that have enums or sealed classes. */
		val DEFAULT_PACKAGES = setOf("kotlin", "kotlin.annotation", "kotlin.collections", "kotlin.io", "kotlin.text", "java.lang")
	}
}
