package dev.mutwakil.androidide.filetree

import androidx.annotation.DrawableRes
import java.io.File
import java.io.IOException

/**
 * What the directories of a Gradle project are for. It goes by the names that Gradle and the Android plugin use
 * unless told otherwise, as the tree is also there before the project was synced.
 */
internal object ProjectLayout {
	private const val MAX_MODULE_DEPTH = 6
	private const val MAX_BUILD_FILE_SIZE = 256 * 1024L
	private const val MAIN = "main"

	private val BUILD_FILES = listOf("build.gradle.kts", "build.gradle")
	private val NO_MODULES_IN = setOf("src", "build", "node_modules", "gradle")
	val SOURCES = listOf("java", "kotlin")
	private val RESOURCES = setOf("res", "resources", "assets")

	private val APPLICATION = Regex("""com\.android\.application|plugins\.[\w.]*android[\w.]*application""", RegexOption.IGNORE_CASE)
	private val LIBRARY = Regex("""com\.android\.(library|test|dynamic-feature)|plugins\.[\w.]*android[\w.]*library""", RegexOption.IGNORE_CASE)

	fun buildFileOf(directory: File): File? = BUILD_FILES.map { File(directory, it) }.firstOrNull { it.isFile }

	/** The directories of the modules below [project], and its own if it has sources. */
	fun modulesOf(project: File): List<File> {
		val modules = mutableListOf<File>()

		fun visit(
			directory: File,
			depth: Int,
		) {
			if (buildFileOf(directory) != null && (depth > 0 || File(directory, "src").isDirectory)) modules += directory
			if (depth == MAX_MODULE_DEPTH) return
			for (child in Listing(directory).directories) {
				if (!child.name.startsWith(".") && child.name !in NO_MODULES_IN) visit(child, depth + 1)
			}
		}
		visit(project, 0)
		return modules
	}

	@DrawableRes
	fun iconOfModule(module: File): Int {
		val script =
			try {
				buildFileOf(module)?.takeIf { it.length() <= MAX_BUILD_FILE_SIZE }?.readText().orEmpty()
			} catch (_: IOException) {
				""
			}
		return when {
			APPLICATION.containsMatchIn(script.withoutComments()) -> R.drawable.file_tree_android_module
			LIBRARY.containsMatchIn(script.withoutComments()) -> R.drawable.file_tree_library_module
			else -> R.drawable.file_tree_module
		}
	}

	private fun String.withoutComments() = lineSequence().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")

	/** The source sets of [module], the main one first. */
	fun sourceSetsOf(module: File): List<File> = Listing(File(module, "src")).directories.sortedBy { it.name != MAIN }

	/** What a file of [sourceSet] is marked with, or null if it is the main one. */
	fun noteOf(sourceSet: File): String? = sourceSet.name.takeIf { it != MAIN }

	/** Whether [directory] is the root of Java or Kotlin packages. */
	fun isSourceRoot(directory: File): Boolean = directory.name in SOURCES && directory.isInSourceSet()

	@DrawableRes
	fun iconOfDirectory(directory: File): Int =
		when {
			isSourceRoot(directory) -> if (directory.isOfTests()) R.drawable.file_tree_test_root else R.drawable.file_tree_source_root
			directory.name in RESOURCES && directory.isInSourceSet() -> if (directory.isOfTests()) R.drawable.file_tree_test_resources_root else R.drawable.file_tree_resources_root
			directory.name == ".gradle" -> R.drawable.file_tree_excluded_root
			directory.name == "build" && directory.parentFile?.let(::buildFileOf) != null -> R.drawable.file_tree_excluded_root
			buildFileOf(directory) != null -> iconOfModule(directory)
			else -> R.drawable.file_tree_folder
		}

	private fun File.isInSourceSet() = parentFile?.parentFile?.name == "src"

	private fun File.isOfTests(): Boolean {
		val sourceSet = parentFile?.name.orEmpty()
		return sourceSet.startsWith("test") || sourceSet.startsWith("androidTest")
	}
}
