package dev.mutwakil.androidide.projects.util

import dev.mutwakil.androidide.project.Common.LibraryInfo
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.models.compileJarFiles
import dev.mutwakil.androidide.utils.Environment
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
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
 * package and the stubs of its platforms, and the `-sources.jar` files in Gradle's cache, which a sync
 * downloads. [coordinatesOf] tells which library a JAR on the classpath belongs to.
 */
class LibrarySources(
	private val androidHome: () -> File?,
	private val gradleHome: () -> File?,
	private val sdkArchives: () -> File? = { null },
	private val coordinatesOf: (jar: File) -> LibraryInfo? = { null },
) {
	/**
	 * The files that can declare [classFile], such as `com/a/B$C.class` in [jar]; the likeliest first.
	 * Kotlin does not name files after classes, so files of the same package that mention [name] follow.
	 *
	 * Reads archives, so never call it on the main thread. A file is read only when the sequence gets to
	 * it. The sequence ends early once [budget] is spent, and leaves out files above [MAX_FILE_SIZE].
	 */
	fun find(
		jar: File,
		classFile: String,
		name: String,
		budget: ReadBudget = ReadBudget(),
	): Sequence<LibrarySource> {
		val binaryName = classFile.removePrefix("/").removeSuffix(".class")
		val packagePath = binaryName.substringBeforeLast('/', missingDelimiterValue = "")
		val outermost = binaryName.substringAfterLast('/').substringBefore('$')
		val fileNames = listOf("$outermost.java", "$outermost.kt", outermost.removeSuffix("Kt") + ".kt").distinct()
		// Not remembered, since better sources can be downloaded at any time.
		val roots = rootsOf(jar)
		return sequence {
			for (root in roots) {
				if (!budget.canSearch) return@sequence
				val files = Listing(fileNames)
				if (root.isDirectory) {
					listFiles(File(root, packagePath), files)
				} else {
					listEntries(root, packagePath, isSdkArchive = root.extension == SDK_ARCHIVE, files, budget)
				}
				val named = files.named.sortedBy { fileNames.indexOf(it.fileName) }
				// The others are read in small groups, since most searches end before the last.
				for (group in listOf(named) + files.others.chunked(GROUP_SIZE)) {
					for (source in read(root, group, budget)) {
						if (source.fileName in fileNames || name in source.text) yield(source)
					}
					if (budget.isSpent) {
						log.info("Stopped looking for {} in {}: too much to read", classFile, root)
						return@sequence
					}
				}
			}
		}
	}

	/** [find] for one request, whose searches share a budget. */
	fun forRequest(checkCancelled: () -> Unit): (jar: File, classFile: String, name: String) -> Sequence<LibrarySource> {
		val budget = ReadBudget(checkCancelled = checkCancelled)
		return { jar, classFile, name -> find(jar, classFile, name, budget) }
	}

	/** Where a source file is: its path in the directory or archive it was listed from. */
	private class Listed(
		val path: String,
	) {
		val fileName = path.substringAfterLast('/')
	}

	/**
	 * The files that can hold the declaration. An archive can list any number, so it keeps [MAX_LISTED]
	 * of each kind, which is all that a request can read.
	 */
	private class Listing(
		private val fileNames: List<String>,
	) {
		val named = mutableListOf<Listed>()
		val others = mutableListOf<Listed>()

		fun add(path: String) {
			val file = Listed(path)
			when {
				file.fileName in fileNames -> if (named.size < MAX_LISTED) named += file
				!path.endsWith(".kt") -> Unit
				others.size < MAX_LISTED -> others += file
			}
		}
	}

	private fun listFiles(
		directory: File,
		files: Listing,
	) = directory.listFiles().orEmpty().forEach { if (it.isFile) files.add(it.path) }

	private fun listEntries(
		archive: File,
		packagePath: String,
		isSdkArchive: Boolean,
		files: Listing,
		budget: ReadBudget,
	) {
		try {
			ZipFile(archive).use { zip ->
				for ((index, entry) in zip.entries().asSequence().withIndex()) {
					if (index % CANCEL_INTERVAL == 0) budget.checkCancelled()
					if (!budget.takeEntry()) {
						log.info("Stopped listing {}: too many entries", archive)
						break
					}
					if (entry.isDirectory) continue
					// Directories can be above the packages: a multiplatform library has one for each source
					// set. In the archives of the SDK's sources it is `src` or none, and `com.android.view` is not `android.view`.
					val directory = entry.name.substringBeforeLast('/', missingDelimiterValue = "")
					val isBelow = if (isSdkArchive) directory == "src/$packagePath" else directory.endsWith("/$packagePath")
					if (directory == packagePath || isBelow) files.add(entry.name)
				}
			}
		} catch (e: IOException) {
			log.warn("Cannot read {}", archive, e)
		}
	}

	private fun read(
		root: File,
		files: List<Listed>,
		budget: ReadBudget,
	): List<LibrarySource> {
		if (files.isEmpty()) return emptyList()
		if (root.isDirectory) return files.mapNotNull { file -> readOne(file, budget) { File(file.path).inputStream() } }
		return try {
			ZipFile(root).use { zip ->
				files.mapNotNull { file -> readOne(file, budget) { zip.getEntry(file.path)?.let(zip::getInputStream) } }
			}
		} catch (e: IOException) {
			log.warn("Cannot read {}", root, e)
			emptyList()
		}
	}

	private fun readOne(
		file: Listed,
		budget: ReadBudget,
		open: () -> InputStream?,
	): LibrarySource? =
		try {
			budget.read(open)?.let { LibrarySource(file.fileName, it) }
		} catch (e: IOException) {
			log.warn("Cannot read {}", file.path, e)
			null
		}

	/**
	 * What one request may still read, over all its searches, and how many archive entries it may pass to
	 * find it. Sizes are counted while reading: an archive can state any. [checkCancelled] is called
	 * before each file.
	 */
	class ReadBudget(
		private var entriesLeft: Int = MAX_ENTRIES,
		internal val checkCancelled: () -> Unit = {},
	) {
		private var left = MAX_TOTAL_SIZE

		internal val isSpent: Boolean
			get() = left <= 0

		/** Whether listing another archive can still lead to something. */
		internal val canSearch: Boolean
			get() = !isSpent && entriesLeft > 0

		internal fun takeEntry(): Boolean = (entriesLeft > 0).also { if (it) entriesLeft-- }

		/** The text [open] gives, or null when it is too long. */
		internal fun read(open: () -> InputStream?): String? {
			checkCancelled()
			if (isSpent) return null
			left -= FILE_COST
			val limit = left.coerceIn(0, MAX_FILE_SIZE)
			val bytes = ByteArrayOutputStream()
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			open()?.use { input ->
				while (bytes.size() <= limit) {
					val count = input.read(buffer)
					if (count < 0) break
					bytes.write(buffer, 0, count)
					// At once, since a damaged file can fail after any part of it.
					left -= count
				}
			} ?: return null
			return if (bytes.size() > limit) null else bytes.toByteArray().decodeToString()
		}
	}

	private fun rootsOf(jar: File): List<File> =
		if (jar.name == ANDROID_JAR) {
			sdkSources(jar)
		} else {
			listOfNotNull(librarySources(jar))
		}

	/**
	 * The sources of the platform of [androidJar], such as `android-37.0`, then its stubs, then,
	 * without sources of its own, the newest ones of another platform. The stubs come with the platform, but have comments only for
	 * the `java` packages and a few others.
	 */
	private fun sdkSources(androidJar: File): List<File> {
		val platform = androidJar.parentFile ?: return emptyList()
		val directories = androidHome()?.let { File(it, "sources").listFiles { file -> file.isDirectory } }.orEmpty()
		val archives = sdkArchives()?.listFiles { file -> file.extension == SDK_ARCHIVE }.orEmpty()
		val all = directories.toList() + archives.toList()
		val level = apiLevel(platform.name)
		// Only what can be chosen is opened, since this runs for each search.
		val own =
			all.firstOrNull { it.name.removeSuffix(".$SDK_ARCHIVE") == platform.name && isUsable(it) }
				?: all.firstOrNull { level != null && apiLevel(it.name) == level && isUsable(it) }
		val stubs = File(platform, "android-stubs-src.jar").takeIf(File::isFile)
		val closest = if (own == null) all.sortedByDescending { apiLevel(it.name) ?: 0 }.firstOrNull(::isUsable) else null
		return listOfNotNull(own, stubs, closest)
	}

	private fun isUsable(sources: File): Boolean = sources.isDirectory || isReadable(sources)

	private fun apiLevel(platform: String): Int? = PLATFORM.find(platform)?.groupValues?.get(1)?.toInt()

	private fun librarySources(jar: File): File? {
		// In Gradle's cache, a JAR is at `<group>/<artifact>/<version>/<hash>/<artifact>-<version>.jar`.
		val version = jar.parentFile?.parentFile
		if (version?.parentFile?.parentFile?.parentFile?.name == GRADLE_FILES) return sourcesIn(version)
		val library = coordinatesOf(jar) ?: return extractedLibrarySources(jar)
		return moduleFiles()?.let { sourcesIn(File(it, "${library.group}/${library.name}/${library.version}")) }
	}

	private fun moduleFiles(): File? = gradleHome()?.let { File(it, "caches/modules-2/$GRADLE_FILES") }

	/**
	 * For the classes of an AAR, which Gradle extracts to `transforms/<hash>/transformed/<artifact>-<version>/jars/`.
	 * The path does not hold the group, so this finds nothing when several groups have such an artifact.
	 */
	private fun extractedLibrarySources(jar: File): File? {
		val transformed = generateSequence(jar) { it.parentFile }.firstOrNull { it.parentFile?.name == "transformed" } ?: return null
		val library = transformed.name.removeSuffix(".jar").removePrefix("jetified-")
		val groups = moduleFiles()?.listFiles().orEmpty()
		val dashes = library.indices.filter { library[it] == '-' }
		val found = dashes.flatMap { dash ->
			val artifact = library.substring(0, dash)
			val version = library.substring(dash + 1)
			groups.mapNotNull { group -> sourcesIn(File(group, "$artifact/$version")) }
		}
		return found.singleOrNull()
	}

	private fun sourcesIn(version: File): File? =
		version
			.listFiles()
			.orEmpty()
			.flatMap { it.listFiles().orEmpty().asList() }
			.firstOrNull { it.name.endsWith("-sources.jar") }

	companion object {
		private val log = LoggerFactory.getLogger(LibrarySources::class.java)
		private const val ANDROID_JAR = "android.jar"
		private const val SDK_ARCHIVE = "zip"
		private const val GRADLE_FILES = "files-2.1"

		/** The largest source of the SDK, `View.java`, has 1.4 MB. */
		private const val MAX_FILE_SIZE = 2 * 1024 * 1024

		/** Opening a file takes time too, however small it is. */
		private const val FILE_COST = 1024

		/** For the files of one request together. */
		private const val MAX_TOTAL_SIZE = 8 * 1024 * 1024
		private const val GROUP_SIZE = 16
		private const val MAX_LISTED = MAX_TOTAL_SIZE / FILE_COST

		/** For the archives of one request together. The SDK's largest has some ten thousand. */
		private const val MAX_ENTRIES = 1_000_000
		private const val CANCEL_INTERVAL = 256
		private val PLATFORM = Regex("""^android-(\d+)""")

		/** Whether [archive] is there and can be opened. */
		fun isReadable(archive: File): Boolean =
			try {
				archive.isFile && ZipFile(archive).use { true }
			} catch (e: IOException) {
				log.warn("Cannot open {}: {}", archive, e.message)
				false
			}

		/** The sources on this device. */
		@JvmField
		val instance = LibrarySources({ Environment.ANDROID_HOME }, { Environment.GRADLE_USER_HOME }, { Environment.SDK_SOURCES_DIR }, ::libraryOf)

		/** The library of the open project whose classes are in [jar]. */
		private fun libraryOf(jar: File): LibraryInfo? =
			IProjectManager
				.getInstance()
				.workspace
				?.findAndroidModules()
				.orEmpty()
				.asSequence()
				.flatMap { it.variantDependencies.librariesMap.values }
				.firstOrNull { it.hasLibraryInfo() && it.hasAndroidLibraryData() && jar in it.androidLibraryData.compileJarFiles }
				?.libraryInfo
	}
}
