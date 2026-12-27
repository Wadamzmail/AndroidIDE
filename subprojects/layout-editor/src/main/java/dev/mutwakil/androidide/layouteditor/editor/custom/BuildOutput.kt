package dev.mutwakil.androidide.layouteditor.editor.custom

import java.io.File

/** The files of a build that [ProjectViews] loads. */
internal class BuildOutput(
	/** An APK, or the dex files that Gradle merges before it packages one. */
	val code: List<File>,
	/** The resources of the same variant as they were linked last, which can be after [code] was built. */
	val linkedResources: File?,
	private val isDebug: Boolean,
) {
	val isApk: Boolean = code.first().extension == "apk"

	val modified: Long = code.maxOf { it.lastModified() }

	companion object {
		private val DEBUG_THEN_NEWEST = compareBy<BuildOutput> { it.isDebug }.thenBy { it.modified }

		/** The newest output of the module that has [layoutFile], or else of the project. A debug one goes first. */
		fun find(layoutFile: File): BuildOutput? {
			val parents = generateSequence(layoutFile.absoluteFile.parentFile) { it.parentFile }.toList()
			val module = parents.firstOrNull { it.name == "src" }?.parentFile ?: return null
			newestIn(module)?.let { return it }

			val root =
				parents.lastOrNull { File(it, "settings.gradle").isFile || File(it, "settings.gradle.kts").isFile }
					?: return null
			return root
				.walkTopDown()
				.maxDepth(3)
				.onEnter { it == root || (it.name != "build" && it.name != "src" && !it.name.startsWith(".")) }
				.filter { File(it, "build").isDirectory }
				.mapNotNull(::newestIn)
				.maxWithOrNull(DEBUG_THEN_NEWEST)
		}

		private fun newestIn(module: File): BuildOutput? = (apksIn(module) + dexIn(module)).maxWithOrNull(DEBUG_THEN_NEWEST)

		private fun apksIn(module: File): Sequence<BuildOutput> =
			sequenceOf("build/outputs/apk", "build/intermediates/apk")
				.map { File(module, it) }
				.flatMap { dir ->
					dir
						.walkTopDown()
						.maxDepth(5)
						.filter { it.isFile && it.extension == "apk" && "androidTest" !in it.path }
						// apk/free/debug has the variant freeDebug.
						.map { it to it.parentFile!!.toRelativeString(dir).split(File.separatorChar) }
						.map { (apk, names) ->
							val variant = names.joinToString("") { it.replaceFirstChar(Char::uppercase) }
							output(module, variant.replaceFirstChar(Char::lowercase), listOf(apk))
						}
				}

		private fun dexIn(module: File): Sequence<BuildOutput> =
			File(module, "build/intermediates/dex")
				.listFiles { dir -> dir.isDirectory && !dir.name.endsWith("Test") }
				.orEmpty()
				.asSequence()
				.map { dir -> dir.name to dir.walkTopDown().filter { it.isFile && it.extension == "dex" }.sortedBy { it.path }.toList() }
				.filter { (_, dex) -> dex.isNotEmpty() }
				.map { (variant, dex) -> output(module, variant, dex) }

		private fun output(
			module: File,
			variant: String,
			code: List<File>,
		) = BuildOutput(code, linkedResources(module, variant), variant.endsWith("debug", ignoreCase = true))

		private fun linkedResources(
			module: File,
			variant: String,
		): File? =
			// The second is where older versions of the Android Gradle plugin have them.
			sequenceOf("linked_resources_binary_format", "processed_res")
				.map { File(module, "build/intermediates/$it/$variant") }
				.flatMap { it.walkTopDown() }
				.filter { it.isFile && it.extension == "ap_" }
				.maxByOrNull { it.lastModified() }
	}
}
