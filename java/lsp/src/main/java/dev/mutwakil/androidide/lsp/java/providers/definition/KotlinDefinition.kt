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
