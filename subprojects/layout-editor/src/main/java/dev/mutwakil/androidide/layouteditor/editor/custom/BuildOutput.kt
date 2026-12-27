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
	/** The directories with the native libraries of each ABI, if [code] does not have them. */
	val nativeLibraries: List<File>,
	private val variant: String,
) {
	private val isDebug = variant.endsWith("debug", ignoreCase = true)

	val isApk: Boolean = code.first().extension == "apk"

	val modified: Long = code.maxOf { it.lastModified() }

	companion object {
		private val DEBUG_THEN_NEWEST = compareByDescending<BuildOutput> { it.isDebug }.thenByDescending { it.modified }

		/**
		 * The outputs of [target]'s app, those of its variant first. Without a [target], they are the ones of
		 * the module that has [layoutFile], or else of the project. Debug ones go first, and then newer ones.
		 */
		fun find(
			layoutFile: File,
			target: BuildTarget? = null,
		): List<BuildOutput> {
			if (target != null) {
				val outputs = outputsIn(target.buildDir)
				return outputs.sortedByDescending { it.variant == target.variant }
			}
			val parents = generateSequence(layoutFile.absoluteFile.parentFile) { it.parentFile }.toList()
			val module = parents.firstOrNull { it.name == "src" }?.parentFile ?: return emptyList()
			outputsIn(File(module, "build")).ifEmpty { null }?.let { return it }

			val root =
				parents.lastOrNull { File(it, "settings.gradle").isFile || File(it, "settings.gradle.kts").isFile }
					?: return emptyList()
			return root
				.walkTopDown()
				.maxDepth(3)
				.onEnter { it == root || (it.name != "build" && it.name != "src" && !it.name.startsWith(".")) }
				.filter { File(it, "build").isDirectory }
				.flatMap { outputsIn(File(it, "build")) }
				.sortedWith(DEBUG_THEN_NEWEST)
				.toList()
		}

		private fun outputsIn(buildDir: File): List<BuildOutput> = (apksIn(buildDir) + dexIn(buildDir)).sortedWith(DEBUG_THEN_NEWEST).toList()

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
				// Libraries alone are left by a build that failed before the app's own code.
				.filter { (_, dex) -> dex.any { "mergeExtDex" !in it.path && "mergeLibDex" !in it.path } }
				.map { (variant, dex) -> output(buildDir, variant, dex) }

		private fun output(
			buildDir: File,
			variant: String,
			code: List<File>,
		) = BuildOutput(code, linkedResources(buildDir, variant), nativeLibraries(buildDir, variant), variant)

		private fun nativeLibraries(
			buildDir: File,
			variant: String,
		): List<File> =
			File(buildDir, "intermediates/merged_native_libs/$variant")
				.walkTopDown()
				.maxDepth(4)
				.filter { it.isDirectory && it.parentFile?.name == "lib" }
				.toList()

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
