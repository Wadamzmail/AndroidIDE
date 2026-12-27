package dev.mutwakil.androidide.layouteditor.editor.custom

import java.io.File

/** The build directory of an app and the variant that is selected for it. */
internal class BuildTarget(
	val buildDir: File,
	val variant: String,
)

/** The files of a build that [ProjectViews] loads. */
internal class BuildOutput(
	/** An APK, or the dex files that Gradle merges before it packages one. */
	val code: List<File>,
	/** The resources of the same variant as they were linked last, which can be after [code] was built. */
	val linkedResources: File?,
	private val variant: String,
) {
	private val isDebug = variant.endsWith("debug", ignoreCase = true)

	val isApk: Boolean = code.first().extension == "apk"

	val modified: Long = code.maxOf { it.lastModified() }

	companion object {
		private val DEBUG_THEN_NEWEST = compareBy<BuildOutput> { it.isDebug }.thenBy { it.modified }

		/**
		 * The newest output of [target]'s variant, or else of its app. Without a [target], it is the one of
		 * the module that has [layoutFile], or else of the project. A debug one goes first.
		 */
		fun find(
			layoutFile: File,
			target: BuildTarget? = null,
		): BuildOutput? {
			if (target != null) {
				val outputs = outputsIn(target.buildDir).toList()
				return outputs.filter { it.variant == target.variant }.maxByOrNull { it.modified } ?: outputs.maxWithOrNull(DEBUG_THEN_NEWEST)
			}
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

		private fun newestIn(module: File): BuildOutput? = outputsIn(File(module, "build")).maxWithOrNull(DEBUG_THEN_NEWEST)

		private fun outputsIn(buildDir: File): Sequence<BuildOutput> = apksIn(buildDir) + dexIn(buildDir)

		private fun apksIn(buildDir: File): Sequence<BuildOutput> =
			sequenceOf("outputs/apk", "intermediates/apk")
				.map { File(buildDir, it) }
				.flatMap { dir ->
					dir
						.walkTopDown()
						.maxDepth(5)
						.filter { it.isFile && it.extension == "apk" && "androidTest" !in it.path }
						// apk/free/debug has the variant freeDebug.
						.map { it to it.parentFile!!.toRelativeString(dir).split(File.separatorChar) }
						.map { (apk, names) ->
							val variant = names.joinToString("") { it.replaceFirstChar(Char::uppercase) }
							output(buildDir, variant.replaceFirstChar(Char::lowercase), listOf(apk))
						}
				}

		private fun dexIn(buildDir: File): Sequence<BuildOutput> =
			File(buildDir, "intermediates/dex")
				.listFiles { dir -> dir.isDirectory && !dir.name.endsWith("Test") }
				.orEmpty()
				.asSequence()
				.map { dir -> dir.name to dir.walkTopDown().filter { it.isFile && it.extension == "dex" }.sortedBy { it.path }.toList() }
				.filter { (_, dex) -> dex.isNotEmpty() }
				.map { (variant, dex) -> output(buildDir, variant, dex) }

		private fun output(
			buildDir: File,
			variant: String,
			code: List<File>,
		) = BuildOutput(code, linkedResources(buildDir, variant), variant)

		private fun linkedResources(
			buildDir: File,
			variant: String,
		): File? =
			// The second is where older versions of the Android Gradle plugin have them.
			sequenceOf("linked_resources_binary_format", "processed_res")
				.map { File(buildDir, "intermediates/$it/$variant") }
				.flatMap { it.walkTopDown() }
				.filter { it.isFile && it.extension == "ap_" }
				.maxByOrNull { it.lastModified() }
	}
}
