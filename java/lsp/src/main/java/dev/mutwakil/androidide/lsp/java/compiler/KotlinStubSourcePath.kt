package dev.mutwakil.androidide.lsp.java.compiler

import dev.mutwakil.androidide.utils.ClassTrie
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

/**
 * The Java stubs of Kotlin sources that one compiler sees, one directory per module and scope.
 *
 * Kept apart from the Java source trie: that one also answers "find usages" and the layout editor,
 * and neither may offer a generated file. It is also not left to javac's file manager, which remembers
 * a directory that did not exist yet as missing, so a module's first stubs would never show up.
 *
 * Files are looked up on disk every time; only the list of class names is held, until [invalidate].
 */
class KotlinStubSourcePath(
	roots: Collection<Path>,
) {
	private val roots = roots.map { it.toAbsolutePath().normalize() }

	private var classes: ClassTrie? = null

	/** The top-level classes that have a stub. */
	@Synchronized
	fun classes(): ClassTrie = classes ?: readClasses().also { classes = it }

	/**
	 * Makes [classes] read the directories again. Call it whenever a stub is added or removed.
	 *
	 * Waits for a read in progress, which would otherwise put back the classes from before the change.
	 */
	@Synchronized
	fun invalidate() {
		classes = null
	}

	/** The stub of the top-level class [className], or null when it has none. */
	fun find(className: String): Path? {
		val relativePath = className.replace('.', '/') + JAVA_SUFFIX
		return roots.map { it.resolve(relativePath) }.firstOrNull(Files::isRegularFile)
	}

	/** The stubs in [packageName], and in its subpackages when [recurse] is set. */
	fun list(
		packageName: String,
		recurse: Boolean,
	): List<Path> = roots.flatMap { stubsIn(it.resolve(packageName.replace('.', '/')), recurse) }

	/** The class [file] is the stub of, or null when it is not one of these stubs. */
	fun classNameOf(file: Path): String? {
		val path = file.toAbsolutePath().normalize()
		val root = roots.firstOrNull(path::startsWith) ?: return null
		return root.relativize(path).joinToString(".").removeSuffix(JAVA_SUFFIX)
	}

	private fun readClasses(): ClassTrie {
		val trie = ClassTrie()
		roots.forEach { root -> stubsIn(root, recurse = true).mapNotNull(::classNameOf).forEach(trie::append) }
		return trie
	}

	private fun stubsIn(
		directory: Path,
		recurse: Boolean,
	): List<Path> =
		try {
			Files.newDirectoryStream(directory).use { entries ->
				entries.flatMap { entry ->
					when {
						Files.isDirectory(entry) -> if (recurse) stubsIn(entry, recurse = true) else emptyList()

						// Skips the temporary files stubs are written through.
						entry.extension == "java" && !entry.nameWithoutExtension.startsWith(".") -> listOf(entry)

						else -> emptyList()
					}
				}
			}
		} catch (_: NoSuchFileException) {
			emptyList()
		} catch (_: NotDirectoryException) {
			emptyList()
		} catch (e: IOException) {
			log.warn("Cannot list the Kotlin stubs in {}", directory, e)
			emptyList()
		} catch (e: DirectoryIteratorException) {
			log.warn("Cannot list the Kotlin stubs in {}", directory, e)
			emptyList()
		}

	companion object {
		private const val JAVA_SUFFIX = ".java"
		private val log = LoggerFactory.getLogger(KotlinStubSourcePath::class.java)

		/** For a compiler with no module. */
		@JvmField
		val EMPTY = KotlinStubSourcePath(emptyList())
	}
}
