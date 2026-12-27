package dev.mutwakil.androidide.project.manager.builder

/** Enum representing supported programming language types. */
enum class LanguageType(
	val extension: String,
	val dirName: String,
) {
	JAVA("java", "java"),
	KOTLIN("kt", "kotlin"),
}
