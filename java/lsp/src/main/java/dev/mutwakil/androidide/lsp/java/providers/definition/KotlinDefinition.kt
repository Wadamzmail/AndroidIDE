package dev.mutwakil.androidide.lsp.java.providers.definition

import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.models.Location
import dev.mutwakil.androidide.progress.ICancelChecker
import jdkx.lang.model.element.Element
import jdkx.lang.model.element.ExecutableElement
import jdkx.lang.model.element.TypeElement
import jdkx.lang.model.type.ArrayType
import jdkx.lang.model.type.DeclaredType
import jdkx.lang.model.type.TypeKind
import jdkx.lang.model.type.TypeMirror
import jdkx.lang.model.type.TypeVariable
import java.nio.file.Path

/** [declaration] as javac read it from [stub], a file generated from Kotlin. */
data class KotlinDefinition(
	val stub: Path,
	val declaration: JavaDeclaration,
)

/** Finds the Kotlin source of a [KotlinDefinition], which this server knows only the stub of. */
fun interface KotlinDefinitionFinder {
	suspend fun find(
		definition: KotlinDefinition,
		cancelChecker: ICancelChecker,
	): Location?
}

object JavaDeclarations {
	/** [element] must be a class or a member of one. */
	@JvmStatic
	fun describe(element: Element): JavaDeclaration {
		val classes =
			generateSequence(element, Element::getEnclosingElement)
				.filterIsInstance<TypeElement>()
				.mapTo(ArrayList()) { it.simpleName.toString() }
				.asReversed()
		return JavaDeclaration(
			classNames = classes,
			memberName = if (element is TypeElement) null else element.simpleName.toString(),
			// An erroneous method is one whose arguments match no overload: any of them will do.
			parameterTypes =
				(element as? ExecutableElement)
					?.takeUnless { it.asType().kind == TypeKind.ERROR }
					?.parameters
					?.map { simpleName(it.asType()) },
		)
	}

	private fun simpleName(type: TypeMirror): String =
		when (type) {
			is ArrayType -> simpleName(type.componentType) + "[]"
			is DeclaredType -> type.asElement().simpleName.toString()
			is TypeVariable -> type.asElement().simpleName.toString()
			else -> type.kind.name.lowercase()
		}
}
