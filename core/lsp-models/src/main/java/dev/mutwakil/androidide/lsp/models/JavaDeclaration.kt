package dev.mutwakil.androidide.lsp.models

/**
 * A declaration named the way Java code sees it, for finding what it was compiled from.
 *
 * @property classNames The simple names of the class and those around it, outermost first.
 * @property memberName The method or field, [CONSTRUCTOR], or null for the class itself.
 * @property parameterTypes The qualified names of the parameter types without type arguments, `[]` appended
 *   for an array, or null when the member is a field or its parameters are unknown.
 */
data class JavaDeclaration(
	val classNames: List<String>,
	val memberName: String? = null,
	val parameterTypes: List<String>? = null,
) {
	companion object {
		const val CONSTRUCTOR = "<init>"
	}
}
