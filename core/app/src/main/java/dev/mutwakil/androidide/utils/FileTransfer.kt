package dev.mutwakil.androidide.utils

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.attribute.BasicFileAttributes

/** Copies and moves files and whole directories. Nothing that is there already is ever written over. */
internal object FileTransfer {
	/** Copies [source] into [directory], under another name if its own is taken, and returns the copy. */
	@Throws(IOException::class)
	fun copy(
		source: File,
		directory: File,
	): File {
		checkIsNotIn(source, directory)
		val copy = free(directory, source.name, isDirectory = source.isDirectory)
		try {
			copyTree(source.toPath(), copy.toPath())
		} catch (e: IOException) {
			// Made here, as nothing had this name
			runCatching { Files.walk(copy.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) } }
			throw e
		}
		return copy
	}

	/** Moves [source] into [directory], and returns where it is. It fails if the name is taken there. */
	@Throws(IOException::class)
	fun move(
		source: File,
		directory: File,
	): File {
		checkIsNotIn(source, directory)
		val target = File(directory, source.name)
		if (target == source) return source
		Files.move(source.toPath(), target.toPath())
		return target
	}

	/** A name for a copy that is not taken: `a.txt`, `a_copy.txt`, `a_copy2.txt`, and so on. */
	private fun free(
		directory: File,
		name: String,
		isDirectory: Boolean,
	): File {
		// A name that begins with a dot has no extension, and the dots of a directory are part of its name
		val dot = if (isDirectory) -1 else name.lastIndexOf('.')
		val base = if (dot > 0) name.substring(0, dot) else name
		val extension = name.substring(base.length)
		val names = sequenceOf(name, "${base}_copy$extension") + generateSequence(2) { it + 1 }.map { "${base}_copy$it$extension" }
		return names.map { File(directory, it) }.first { !Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
	}

	private fun checkIsNotIn(
		source: File,
		directory: File,
	) {
		if (source.isDirectory && directory.canonicalFile.startsWith(source.canonicalFile)) throw IOException("$directory is in $source")
	}

	/** Links are copied as links, and not what they lead to. */
	private fun copyTree(
		source: Path,
		target: Path,
	) {
		Files.walkFileTree(
			source,
			object : SimpleFileVisitor<Path>() {
				override fun preVisitDirectory(
					directory: Path,
					attributes: BasicFileAttributes,
				): FileVisitResult {
					Files.createDirectory(target.resolve(source.relativize(directory)))
					return FileVisitResult.CONTINUE
				}

				override fun visitFile(
					file: Path,
					attributes: BasicFileAttributes,
				): FileVisitResult {
					// Of a single file the relative path is empty, and resolves to the target itself
					Files.copy(file, target.resolve(source.relativize(file)), COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
					return FileVisitResult.CONTINUE
				}
			},
		)
	}
}
