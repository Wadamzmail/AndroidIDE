package dev.mutwakil.androidide.lsp.java.providers.definition

import dev.mutwakil.androidide.lsp.java.compiler.CompilerProvider
import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.models.Location
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.api.ModuleProject
import jdkx.lang.model.element.Element
import jdkx.lang.model.element.ExecutableElement
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.type.ArrayType
import jdkx.lang.model.type.DeclaredType
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import jdkx.lang.model.type.TypeVariable
import java.nio.file.Path
import java.nio.file.Paths

/** [declaration] as javac read it from [stub], a file generated from Kotlin. */
data class KotlinDefinition(
	val stub: Path,
	val declaration: JavaDeclaration,
)

/** Finds the Kotlin source of a [KotlinDefinition], which this server knows only the stub of. */
fun interface KotlinDefinitionFinder {
	/** With [isExact], null when the declaration itself is not there, instead of the closest place to go to. */
	suspend fun find(
		definition: KotlinDefinition,
		cancelChecker: ICancelChecker,
		isExact: Boolean,
	): Location?
}

object JavaDeclarations {
	/** [element] must be a class or a member of one. */
	@JvmStatic
	fun describe(element: Element): JavaDeclaration {
		// javac makes a class of any member it cannot find, such as a method whose arguments match no overload.
		val isUnknownMember = element.asType().kind == TypeKind.ERROR && element.enclosingElement is TypeElement
		val classes =
			generateSequence(if (isUnknownMember) element.enclosingElement else element, Element::getEnclosingElement)
				.filterIsInstance<TypeElement>()
				.mapTo(ArrayList()) { it.simpleName.toString() }
				.asReversed()
		return JavaDeclaration(
			classNames = classes,
			memberName = if (element is TypeElement && !isUnknownMember) null else element.simpleName.toString(),
			parameterTypes = (element as? ExecutableElement)?.parameters?.map { typeName(it.asType()) },
		)
	}

	private fun typeName(type: TypeMirror): String =
		when (type) {
			is ArrayType -> typeName(type.componentType) + "[]"
			is DeclaredType -> (type.asElement() as TypeElement).qualifiedName.toString()
			is TypeVariable -> type.asElement().simpleName.toString()
			else -> type.kind.name.lowercase()
		}
}

object KotlinStubs {
	/** The stub that declares [element], or null when it is not declared in Kotlin. */
	@JvmStatic
	fun stubOf(
		element: Element,
		compiler: CompilerProvider,
	): Path? {
		// A stub is found by the name of its top-level class only.
		val outermost = outermostClass(element) ?: return null
		return compiler
			.findAnywhere(outermost.qualifiedName.toString())
			.map { Paths.get(it.toUri()) }
			.filter(ModuleProject::isJavaStub)
			.orElse(null)
	}

	/** Null for a member of an array or a primitive, and for a class without a name. */
	fun outermostClass(element: Element): TypeElement? =
		generateSequence(element, Element::getEnclosingElement)
			.filterIsInstance<TypeElement>()
			.lastOrNull()
			?.takeIf { it.qualifiedName.isNotEmpty() }
}
