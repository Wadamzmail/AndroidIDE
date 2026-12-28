package dev.mutwakil.androidide.lsp.kotlin.hover

import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPriority
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.isAnalysisCancellation
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.retryingOnPreemption
import dev.mutwakil.androidide.lsp.kotlin.navigation.CaretTarget
import dev.mutwakil.androidide.lsp.kotlin.navigation.symbolsAt
import dev.mutwakil.androidide.lsp.kotlin.navigation.targetAtCaret
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.util.LibrarySources
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("KotlinHover")

/** What the name at the position in [params] is; null when nothing is named there or it does not resolve. */
context(env: AbstractCompilationEnvironment)
internal suspend fun findHoverAt(params: HoverParams): Hover? =
	try {
		val offset = params.position.requireIndex()
		// A command the user gave, like go to definition; see findDefinitionAt.
		retryingOnPreemption(params.cancelChecker, "Hover for ${params.file}") { cancelChecker ->
			env.ktSymbolIndex.withLiveKtFileAsync(params.file) { live ->
				cancelChecker.abortIfCancelled()
				live.read { ktFile ->
					val target = hoverTargetAt(ktFile, offset) ?: return@read null
					live.analyzing(AnalysisPriority.COMMAND, cancelChecker, useSite = target.element) {
						val librarySources: LibrarySourceFinder = { jar, classFile, name ->
							LibrarySources.instance.find(jar, classFile, name, cancelChecker::abortIfCancelled)
						}
						hoverOf(target, env.project, librarySources, cancelChecker)
					}
				}
			}
		}
	} catch (e: Throwable) {
		if (!e.isAnalysisCancellation()) logger.warn("Hover failed for {}", params.file, e)
		null
	}

/**
 * Like [targetAtCaret], and a constructor at its keyword or its start: it has no name, and the start is
 * where the Java server, which asks here about what it uses from Kotlin, was told it is.
 */
internal fun hoverTargetAt(
	file: KtFile,
	offset: Int,
): CaretTarget? {
	targetAtCaret(file, offset)?.let { return it }
	val leaf = file.findElementAt(offset) ?: return null
	val constructor = leaf.getParentOfType<KtConstructor<*>>(strict = false) ?: return null
	val isNamed = leaf.node.elementType == KtTokens.CONSTRUCTOR_KEYWORD || constructor.textRange.startOffset == offset
	return if (isNamed) CaretTarget.Declaration(constructor) else null
}

private val CaretTarget.element: KtElement
	get() =
		when (this) {
			is CaretTarget.Declaration -> declaration
			is CaretTarget.Reference -> element
		}

internal fun KaSession.hoverOf(
	target: CaretTarget,
	project: Project,
	librarySources: LibrarySourceFinder,
	cancelChecker: ICancelChecker,
): Hover? {
	val symbol =
		when (target) {
			is CaretTarget.Declaration -> target.declaration.symbol
			is CaretTarget.Reference -> symbolsAt(target.element).firstOrNull()
		} ?: return null
	val signature = renderSignature(symbol) ?: return null
	val documentation =
		with(DeclarationDocs(project, librarySources, cancelChecker)) { documentationOf(symbol) }
	return Hover(signature, "kotlin", documentation, containerOf(symbol))
}

/** The class that declares [symbol], else its package; null for a local declaration. */
private fun containerOf(symbol: KaSymbol): String? {
	val classId =
		when (symbol) {
			is KaClassLikeSymbol -> {
				val own = symbol.classId ?: return null
				own.outerClassId ?: return own.packageFqName.asString().ifEmpty { null }
			}

			is KaConstructorSymbol -> symbol.containingClassId
			is KaCallableSymbol -> {
				val callable = symbol.callableId ?: return null
				callable.classId ?: return callable.packageName.asString().ifEmpty { null }
			}

			else -> null
		}
	return classId?.asSingleFqName()?.asString()
}
