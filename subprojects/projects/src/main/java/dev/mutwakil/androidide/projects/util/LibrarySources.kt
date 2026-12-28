package dev.mutwakil.androidide.projects.util

import dev.mutwakil.androidide.utils.Environment
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** One source file of a library. */
data class LibrarySource(
	val fileName: String,
	val text: String,
) {
	val isKotlin: Boolean
		get() = fileName.endsWith(".kt")
}

/**
 * Finds the sources of library classes where they are already on the device: the SDK's `sources`
 * package, and the `-sources.jar` files in Gradle's cache. Nothing is downloaded.
 */
class LibrarySources(
	private val androidHome: () -> File?,
	private val gradleHome: () -> File?,
) {
	/**
	 * The files that can declare [classFile], such as `com/a/B$C.class` in [jar]; the likeliest first.
	 * Kotlin does not name files after classes, so files of the same package that mention [name] follow.
	 *
	 * Reads archives, so never call it on the main thread.
	 */
	fun find(
		jar: File,
		classFile: String,
		name: String,
	): Sequence<LibrarySource> {
		val binaryName = classFile.removePrefix("/").removeSuffix(".class")
		val packagePath = binaryName.substringBeforeLast('/', missingDelimiterValue = "")
		val outermost = binaryName.substringAfterLast('/').substringBefore('$')
		val fileNames = listOf("$outermost.java", "$outermost.kt", outermost.removeSuffix("Kt") + ".kt").distinct()
		// Not remembered, since better sources can be downloaded at any time.
		return rootsOf(jar).asSequence().flatMap { root ->
			try {
				if (root.isDirectory) {
					inDirectory(File(root, packagePath), fileNames, name)
				} else {
					inArchive(root, packagePath, fileNames, name)
				}
			} catch (e: IOException) {
				log.warn("Cannot read the sources of {} in {}", classFile, root, e)
				emptySequence()
			}
		}
	}

	private fun inDirectory(
		directory: File,
		fileNames: List<String>,
		name: String,
	): Sequence<LibrarySource> {
		val files = directory.listFiles().orEmpty().filter { it.isFile }
		return ordered(files, fileNames, name, File::getName, ::readOrNull)
	}

	private fun inArchive(
		archive: File,
		packagePath: String,
		fileNames: List<String>,
		name: String,
	): Sequence<LibrarySource> =
		ZipFile(archive).use { zip ->
			// A multiplatform library has a directory for each source set above its packages.
			val entries =
				zip
					.entries()
					.asSequence()
					.filter { !it.isDirectory }
					.filter {
						val directory = it.name.substringBeforeLast('/', missingDelimiterValue = "")
						directory == packagePath || directory.endsWith("/$packagePath")
					}.toList()
			ordered(entries, fileNames, name, { it.name.substringAfterLast('/') }) { entry ->
				zip.getInputStream(entry).use { it.readBytes().decodeToString() }
			}.toList().asSequence()
		}

	private fun <T> ordered(
		files: List<T>,
		fileNames: List<String>,
		name: String,
		nameOf: (T) -> String,
		read: (T) -> String?,
	): Sequence<LibrarySource> {
		val (named, others) = files.partition { nameOf(it) in fileNames }
		return named.sortedBy { fileNames.indexOf(nameOf(it)) }.asSequence().mapNotNull { file -> read(file)?.let { LibrarySource(nameOf(file), it) } } +
			others
				.asSequence()
				.filter { nameOf(it).endsWith(".kt") }
				.mapNotNull { file -> read(file)?.let { LibrarySource(nameOf(file), it) } }
				.filter { name in it.text }
	}

	/** The file is read when the sequence gets to it, which can be long after [find]. */
	private fun readOrNull(file: File): String? =
		try {
			file.readText()
		} catch (e: IOException) {
			log.warn("Cannot read {}", file, e)
			null
		}

	private fun rootsOf(jar: File): List<File> =
		if (jar.name == "android.jar") {
			listOfNotNull(sdkSources(jar.parentFile?.name))
		} else {
			siblingSources(jar)?.let(::listOf) ?: extractedLibrarySources(jar)
		}

	/** The sources of [platform], such as `android-37.0`, or those of the newest platform that has them. */
	private fun sdkSources(platform: String?): File? {
		val all = File(androidHome() ?: return null, "sources").listFiles { file -> file.isDirectory }.orEmpty()
		val level = platform?.let(::apiLevel)
		return all.firstOrNull { it.name == platform }
			?: all.firstOrNull { level != null && apiLevel(it.name) == level }
			?: all.maxByOrNull { apiLevel(it.name) ?: 0 }
	}

	private fun apiLevel(platform: String): Int? = PLATFORM.find(platform)?.groupValues?.get(1)?.toInt()

	/** For a JAR in Gradle's cache, `<group>/<artifact>/<version>/<hash>/<artifact>-<version>.jar`. */
	private fun siblingSources(jar: File): File? =
		jar.parentFile
			?.parentFile
			?.takeIf { it.parentFile?.parentFile?.parentFile?.name == GRADLE_FILES }
			?.let { sourcesIn(it, jar.nameWithoutExtension) }

	/**
	 * For the classes of an AAR, which Gradle extracts to `transforms/<hash>/transformed/<artifact>-<version>/jars/`.
	 * The path does not hold the group, so there is one archive for each group that has such an artifact.
	 */
	private fun extractedLibrarySources(jar: File): List<File> {
		val transformed = generateSequence(jar) { it.parentFile }.firstOrNull { it.parentFile?.name == "transformed" } ?: return emptyList()
		val library = transformed.name.removeSuffix(".jar").removePrefix("jetified-")
		val groups = File(gradleHome() ?: return emptyList(), "caches/modules-2/$GRADLE_FILES").listFiles().orEmpty()
		val dashes = library.indices.filter { library[it] == '-' }
		return dashes.flatMap { dash ->
			val artifact = library.substring(0, dash)
			val version = library.substring(dash + 1)
			groups.mapNotNull { group -> sourcesIn(File(group, "$artifact/$version"), library) }
		}
	}

	private fun sourcesIn(
		version: File,
		library: String,
	): File? =
		version
			.listFiles()
			.orEmpty()
			.map { File(it, "$library-sources.jar") }
			.firstOrNull(File::isFile)

	companion object {
		private val log = LoggerFactory.getLogger(LibrarySources::class.java)
		private const val GRADLE_FILES = "files-2.1"
		private val PLATFORM = Regex("""^android-(\d+)""")

		/** The sources on this device. */
		@JvmField
		val instance = LibrarySources({ Environment.ANDROID_HOME }, { Environment.GRADLE_USER_HOME })
	}
}
