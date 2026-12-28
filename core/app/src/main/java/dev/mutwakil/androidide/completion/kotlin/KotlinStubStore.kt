/*
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package dev.mutwakil.androidide.completion.kotlin

import com.google.gson.Gson
import com.google.gson.JsonParseException
import dev.mutwakil.androidide.projects.models.ArtifactScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Stubs generated from the source whose bytes hash to [sourceHash]; see `KotlinJavaStubResult`. */
data class GeneratedStubs(
	val sourceHash: String,
	val stubs: Map<String, String>,
	val hasUnresolvedTypes: Boolean = false,
)

/**
 * The stub files of one module and the records of which Kotlin source each came from.
 *
 * A source owns its stubs through its record, never through file names: one file yields several
 * classes, and the files of a multifile facade share one stub.
 *
 * The record is deleted before a source's stubs change and written after, so an interruption at any
 * point leaves files no record claims, which [reconcile] deletes and generates again. The records of
 * sources that share a stub with it are outdated on disk before that, for the same reason.
 *
 * Methods that return sources return those to generate again.
 *
 * @param moduleDir The module directory; sources are recorded relative to it.
 * @param stubDirOf The stub directory of a scope.
 * @param generatorVersion Records written under another version count as outdated.
 * @param onChanged Called after each stub file that is added, rewritten or deleted. Not a return value,
 *   because a call that fails half way has changed files all the same.
 */
class KotlinStubStore(
	moduleDir: File,
	private val stubDirOf: (ArtifactScope) -> File,
	private val generatorVersion: Int,
	private val onChanged: () -> Unit,
) {
	private val moduleDir = normalize(moduleDir)
	private val completionDir = this.moduleDir.resolve(COMPLETION_DIR)
	private val recordsDir = completionDir.resolve("metadata/kotlin")
	private val gson = Gson()

	private val mutex = locks.computeIfAbsent(this.moduleDir) { Mutex() }

	/** By source path relative to the module. Read from disk once; see [locked] for other writers. */
	private var records: MutableMap<String, StubRecord>? = null

	/** Whether the stubs of [source] are complete and match its saved content. */
	suspend fun isCurrent(
		source: File,
		scope: ArtifactScope,
	): Boolean =
		locked { records ->
			val record = records[keyOf(source)] ?: return@locked false
			record.matches(scope, hashOf(source)) && !record.hasUnresolvedTypes
		}

	/**
	 * Replaces the stubs of [source], or returns null without changing anything when the file no
	 * longer has the content they were generated from.
	 */
	suspend fun update(
		source: File,
		scope: ArtifactScope,
		generated: GeneratedStubs,
	): List<File>? =
		locked { records ->
			val key = requireNotNull(keyOf(source)) { "$source is outside $moduleDir" }
			val stubDir = stubDir(scope)
			val targets = generated.stubs.mapKeys { (path, _) -> stubPath(stubDir, path) }
			if (hashOf(source) != generated.sourceHash) return@locked null

			val dropped = records[key]?.files().orEmpty() - targets.keys
			val sharers = release(key, dropped, records)
			targets.forEach { (target, content) -> writeIfDifferent(target, content) }
			deleteUnowned(dropped, records)

			val record =
				StubRecord(
					sourcePath = key,
					sourceHash = generated.sourceHash,
					scope = scope.key,
					generatorVersion = generatorVersion,
					hasUnresolvedTypes = generated.hasUnresolvedTypes,
					generatedStubs = generated.stubs.keys.sorted(),
				)
			hideFromVersionControl()
			write(record, records)
			sharers
		}

	/** Deletes the stubs of [source], which may be gone already. */
	suspend fun remove(source: File): List<File> = locked { records -> keyOf(source)?.let { removeRecord(it, records) }.orEmpty() }

	/** The sources whose declarations [stub] holds; more than one for a multifile facade. */
	suspend fun sourcesOf(stub: File): List<File> =
		locked { records ->
			val path = normalize(stub)
			records.values.filter { path in it.files() }.map { moduleDir.resolve(it.sourcePath).toFile() }
		}

	/** The recorded sources at or under [path], which may be a deleted directory. */
	suspend fun sourcesUnder(path: File): List<File> =
		locked { records ->
			val prefix = normalize(path)
			records.keys
				.map(moduleDir::resolve)
				.filter { it.startsWith(prefix) }
				.map(Path::toFile)
		}

	/**
	 * Brings the records and files in line with [sources], every Kotlin source the module has now.
	 *
	 * Stubs of a source that is gone or has changed are deleted at once, since they may describe
	 * declarations that no longer exist, and so is every file no record claims.
	 *
	 * @param sources Lists the files while no stub can be stored. Listed earlier, a source created
	 *   meanwhile would be missing and its new stubs would be deleted.
	 */
	suspend fun reconcile(sources: () -> Map<File, ArtifactScope>): List<File> =
		locked { records ->
			deleteLinks()
			val current = sources().mapNotNull { (file, scope) -> keyOf(file)?.let { it to (file to scope) } }.toMap()
			val incomplete = HashSet<String>()
			for ((key, record) in records.toList()) {
				val (file, scope) = current[key] ?: (null to null)
				if (file == null || scope == null || !record.matches(scope, hashOf(file))) {
					removeRecord(key, records).mapNotNullTo(incomplete, ::keyOf)
				} else if (record.hasUnresolvedTypes) {
					incomplete += key
				}
			}
			val owned = records.values.flatMapTo(HashSet()) { it.files() }
			stubDirs().flatMap(::filesUnder).filterNot(owned::contains).forEach(::delete)
			current.filterKeys { it !in records || it in incomplete }.values.map { (file, _) -> file }
		}

	/**
	 * Runs [block] while no other store of this module does.
	 *
	 * Reopening a project makes a new store while the last write of the old one may still run. The new
	 * one waits for it before reading the records, and the cancelled old one gets no further turn.
	 */
	private suspend fun <R> locked(block: (MutableMap<String, StubRecord>) -> R): R =
		withContext(Dispatchers.IO) {
			mutex.withLock {
				ensureActive()
				block(records ?: readRecords().also { records = it })
			}
		}

	private fun removeRecord(
		key: String,
		records: MutableMap<String, StubRecord>,
	): List<File> {
		val files = records[key]?.files() ?: return emptyList()
		return release(key, files, records).also { deleteUnowned(files, records) }
	}

	/**
	 * Deletes the record of [key], which gives up [files]. The other owners of those are outdated first,
	 * on disk too: their own content has not changed, so nothing else would tell that they must be
	 * generated without the members that went away. Returns them.
	 */
	private fun release(
		key: String,
		files: Set<Path>,
		records: MutableMap<String, StubRecord>,
	): List<File> {
		val sharers = records.values.filter { it.sourcePath != key && it.files().any(files::contains) }
		sharers.forEach { write(it.copy(sourceHash = ""), records) }
		Files.deleteIfExists(recordFile(key))
		records.remove(key)
		return sharers.map { moduleDir.resolve(it.sourcePath).toFile() }
	}

	private fun write(
		record: StubRecord,
		records: MutableMap<String, StubRecord>,
	) {
		writeAtomically(recordFile(record.sourcePath), gson.toJson(record))
		records[record.sourcePath] = record
	}

	private fun deleteUnowned(
		files: Set<Path>,
		records: Map<String, StubRecord>,
	) {
		if (files.isEmpty()) return
		val owned = records.values.flatMapTo(HashSet()) { it.files() }
		(files - owned).forEach(::delete)
	}

	private fun delete(stub: Path) {
		if (Files.deleteIfExists(stub)) onChanged()
	}

	/** Every stub directory on disk, including those of scopes the selected variant no longer has. */
	private fun stubDirs(): List<Path> =
		completionDir
			.toFile()
			.listFiles { file -> file.isDirectory && file.name.startsWith(STUB_DIR_PREFIX) }
			.orEmpty()
			.map(File::toPath)

	/**
	 * Deletes every symbolic link in the completion directory. A project can come with one, and through
	 * it the paths checked here would lead to files outside, which a cleanup would delete.
	 */
	private fun deleteLinks() = filesUnder(completionDir).filter(Files::isSymbolicLink).forEach(::delete)

	/** Everything under [dir] but directories. Links are listed, not followed, [dir] included. */
	private fun filesUnder(dir: Path): List<Path> {
		if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return emptyList()
		val files = ArrayList<Path>()
		Files.walkFileTree(
			dir,
			object : SimpleFileVisitor<Path>() {
				override fun visitFile(
					file: Path,
					attrs: BasicFileAttributes,
				): FileVisitResult {
					files.add(file)
					return FileVisitResult.CONTINUE
				}
			},
		)
		return files
	}

	private fun readRecords(): MutableMap<String, StubRecord> {
		deleteLinks()
		val result = LinkedHashMap<String, StubRecord>()
		recordsDir.toFile().listFiles(File::isFile).orEmpty().forEach { file ->
			val record = readRecord(file)
			if (record == null) {
				// Its files become orphans, which reconcile deletes.
				file.delete()
			} else {
				result[record.sourcePath] = record
			}
		}
		return result
	}

	/** A record is a file anyone can edit, so it is used only if every path in it stays in its place. */
	private fun readRecord(file: File): StubRecord? =
		try {
			gson.fromJson(file.readText(), StubRecord::class.java)?.takeIf { record ->
				record.schemaVersion == StubRecord.SCHEMA_VERSION &&
					recordFile(record.sourcePath) == file.toPath() &&
					keyOf(moduleDir.resolve(record.sourcePath).toFile()) == record.sourcePath &&
					ArtifactScope.fromKey(record.scope) != null &&
					record.files().size == record.generatedStubs.size
			}
		} catch (e: JsonParseException) {
			log.warn("Discarding the unreadable stub record {}", file, e)
			null
		} catch (e: IllegalArgumentException) {
			log.warn("Discarding the stub record {} with an invalid path", file, e)
			null
		} catch (e: NullPointerException) {
			// Gson leaves a missing field null whatever its Kotlin type says.
			log.warn("Discarding the incomplete stub record {}", file, e)
			null
		}

	private fun StubRecord.matches(
		scope: ArtifactScope,
		hash: String?,
	) = sourceHash == hash && this.scope == scope.key && generatorVersion == this@KotlinStubStore.generatorVersion &&
		files().all(Files::isRegularFile)

	private fun StubRecord.files(): Set<Path> {
		val stubDir = stubDir(requireNotNull(ArtifactScope.fromKey(scope)) { "Unknown scope $scope" })
		return generatedStubs.mapTo(HashSet()) { stubPath(stubDir, it) }
	}

	/** A record names its scope, and with it the directory its stub paths are checked against. */
	private fun stubDir(scope: ArtifactScope): Path {
		val dir = normalize(stubDirOf(scope))
		require(dir.parent == completionDir && dir.fileName.toString().startsWith(STUB_DIR_PREFIX)) { "Not a stub directory: $dir" }
		return dir
	}

	private fun stubPath(
		stubDir: Path,
		relativePath: String,
	): Path {
		val path = stubDir.resolve(relativePath).normalize()
		require(!Paths.get(relativePath).isAbsolute && path != stubDir && path.startsWith(stubDir) && relativePath.endsWith(".java")) {
			"Not a stub path: $relativePath"
		}
		return path
	}

	/** [source] relative to the module with `/` separators, or null when it is outside. */
	private fun keyOf(source: File): String? {
		val path = normalize(source)
		return if (path != moduleDir && path.startsWith(moduleDir)) moduleDir.relativize(path).joinToString("/") else null
	}

	private fun recordFile(key: String): Path = recordsDir.resolve("${sha256(key.toByteArray())}.json")

	private fun hashOf(source: File): String? = if (source.isFile) sha256(source.readBytes()) else null

	private fun writeIfDifferent(
		target: Path,
		content: String,
	) {
		val file = target.toFile()
		if (file.isFile && file.readText() == content) return
		writeAtomically(target, content)
		onChanged()
	}

	/** A module's `.idea` is not covered by the usual `/.idea` ignore rule of the root project. */
	private fun hideFromVersionControl() {
		val ignoreFile = completionDir.resolve(".gitignore")
		if (!Files.exists(ignoreFile)) writeAtomically(ignoreFile, "*\n")
	}

	/** Java completion may read [target] at any moment, so it must never see half a file. */
	private fun writeAtomically(
		target: Path,
		content: String,
	) {
		Files.createDirectories(target.parent)
		val temporary = Files.createTempFile(target.parent, ".stub", ".tmp")
		try {
			Files.write(temporary, content.toByteArray())
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
			}
		} finally {
			Files.deleteIfExists(temporary)
		}
	}

	private data class StubRecord(
		val sourcePath: String,
		val sourceHash: String,
		val scope: String,
		val generatorVersion: Int,
		val hasUnresolvedTypes: Boolean,
		val generatedStubs: List<String>,
		val schemaVersion: Int = SCHEMA_VERSION,
	) {
		companion object {
			const val SCHEMA_VERSION = 2
		}
	}

	private companion object {
		private val log = LoggerFactory.getLogger(KotlinStubStore::class.java)

		const val COMPLETION_DIR = ".idea/completion"
		const val STUB_DIR_PREFIX = "kotlin-stubs"

		/** By module directory, across stores; see [locked]. */
		val locks = ConcurrentHashMap<Path, Mutex>()

		fun normalize(file: File): Path = file.toPath().toAbsolutePath().normalize()

		fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
	}
}
