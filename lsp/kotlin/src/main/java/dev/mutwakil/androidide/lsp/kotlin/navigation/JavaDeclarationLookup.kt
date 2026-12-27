package dev.mutwakil.androidide.lsp.kotlin.navigation

import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPriority
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.isAnalysisCancellation
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.retryingOnPreemption
import dev.mutwakil.androidide.lsp.kotlin.stubs.KotlinJavaStubGenerator
import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.models.Location
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.progress.ICancelChecker
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.com.intellij.psi.PsiArrayType
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiClassType
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.com.intellij.psi.PsiType
import org.slf4j.LoggerFactory
import java.nio.file.Path

private val logger = LoggerFactory.getLogger("JavaDeclarationLookup")

/**
 * Where [declaration], which Java code uses, is written in the Kotlin source at [file].
 *
 * The match goes through the light classes the Java stubs are rendered from, so JVM names (`getX`,
 * `@JvmName`, file facades, companion statics) need no rules of their own here.
 *
 * A member the compiler made up leads to what it was made for: a data class's `copy` to the primary
 * constructor, one the source no longer has or a default constructor to the class. Null when
 * the file has no such class, or could not be analyzed.
 */
context(env: AbstractCompilationEnvironment)
internal suspend fun findJavaDeclarationIn(
	file: Path,
	declaration: JavaDeclaration,
	cancelChecker: ICancelChecker,
): Location? =
	try {
		retryingOnPreemption(cancelChecker, "Java declaration lookup in $file") { checker ->
			env.ktSymbolIndex.withLiveKtFileAsync(file) { live ->
				checker.abortIfCancelled()
				live.analyzing(AnalysisPriority.COMMAND, checker) { ktFile ->
					val outermost =
						KotlinJavaStubGenerator.lightClasses(ktFile).firstOrNull { it.name == declaration.classNames.first() }
							?: return@analyzing null
					// The stub may be older than the source, so stop at the innermost class that is still there.
					val classes =
						declaration.classNames.drop(1).runningFold(outermost as PsiClass?) { parent, name ->
							parent?.findInnerClassByName(name, false)
						}
					val found = classes.filterNotNull()
					val member = if (found.size == declaration.classNames.size) findMember(found.last(), declaration) else null

					(listOfNotNull(member) + found.asReversed())
						.firstNotNullOfOrNull { light -> (light as? KtLightElement<*, *>)?.kotlinOrigin?.let(::locationOfPsi) }
						// A facade has no declaration of its own.
						?: Location(file, Range(Position(0, 0, 0), Position(0, 0, 0)))
				}
			}
		}
	} catch (e: Throwable) {
		if (e.isAnalysisCancellation()) {
			logger.debug("Java declaration lookup in {} was cancelled", file)
		} else {
			logger.warn("Java declaration lookup in {} failed", file, e)
		}
		null
	}

private fun findMember(
	cls: PsiClass,
	declaration: JavaDeclaration,
): PsiElement? {
	val name = declaration.memberName ?: return null
	val parameterTypes = declaration.parameterTypes
	if (parameterTypes == null) {
		cls.findFieldByName(name, false)?.let { return it }
	}
	val methods = if (name == JavaDeclaration.CONSTRUCTOR) cls.constructors else cls.findMethodsByName(name, false)
	return if (parameterTypes == null) methods.firstOrNull() else closestOverload(methods, parameterTypes)
}

/** Not an exact match: a type the stub could not resolve, or one edited since, must not lose the method. */
private fun closestOverload(
	methods: Array<PsiMethod>,
	parameterTypes: List<String>,
): PsiMethod? =
	methods.maxByOrNull { method ->
		val parameters = method.parameterList.parameters
		if (parameters.size != parameterTypes.size) {
			-1
		} else {
			parameters.indices.sumOf { likeness(typeName(parameters[it].type), parameterTypes[it]) }
		}
	}

private fun likeness(
	type: String,
	other: String,
): Int =
	when {
		type == other -> 2

		// One side could not resolve the type, and knows it only as written.
		type.substringAfterLast('.') == other.substringAfterLast('.') -> 1

		else -> 0
	}

private fun typeName(type: PsiType): String =
	when (type) {
		is PsiArrayType -> typeName(type.componentType) + "[]"
		is PsiClassType -> type.rawType().canonicalText
		else -> type.canonicalText
	}
