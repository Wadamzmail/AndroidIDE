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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Stubs generated from the source whose bytes hash to [sourceHash]; see `KotlinJavaStubResult`. */
data class GeneratedStubs(
	val sourceHash: String,
	val stubs: Map<String, String>,
	val hasUnresolvedTypes: Boolean = false,
)

/**
 * What a write did to the stubs.
 *
 * @property changed Whether any stub file was added, rewritten or deleted, so Java caches are stale.
 * @property regenerate Sources that share a stub the write left behind and must render it again
 *   without the member that went away.
 */
data class StubChange(
	val changed: Boolean,
	val regenerate: List<File> = emptyList(),
)

/** What [KotlinStubStore.reconcile] found. */
data class StubReconciliation(
	val changed: Boolean,
	val outdated: List<File>,
)

/**
 * The stub files of one module and the records of which Kotlin source each came from.
 *
 * A source owns its stubs through its record, never through file names: one file yields several
 * classes, and the files of a multifile facade share one stub.
 *
 * The record is deleted before a source's stubs change and written after, so an interruption at any
 * point leaves files no record claims, which [reconcile] deletes and generates again.
 *
 * @param moduleDir The module directory; sources are recorded relative to it.
 * @param stubDirOf The stub directory of a scope.
 * @param generatorVersion Records written under another version count as outdated.
 */
class KotlinStubStore(
	moduleDir: File,
	private val stubDirOf: (ArtifactScope) -> File,
	private val generatorVersion: Int,
) {
	private val moduleDir = normalize(moduleDir)
	private val completionDir = this.moduleDir.resolve(COMPLETION_DIR)
	private val recordsDir = completionDir.resolve("metadata/kotlin")
	private val gson = Gson()

	private val mutex = Mutex()

	/** By source path relative to the module. Read from disk once; this store is the only writer. */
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
	): StubChange? =
		locked { records ->
			val key = requireNotNull(keyOf(source)) { "$source is outside $moduleDir" }
			val stubDir = normalize(stubDirOf(scope))
			val targets = generated.stubs.mapKeys { (path, _) -> stubPath(stubDir, path) }
			if (hashOf(source) != generated.sourceHash) return@locked null

			val previous = records[key]
			forget(key, records)

			var changed = false
			targets.forEach { (target, content) -> if (writeIfDifferent(target, content)) changed = true }
			val dropped = previous?.files().orEmpty() - targets.keys
			val change = deleteUnowned(dropped, records)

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
			writeAtomically(recordFile(key), gson.toJson(record))
			records[key] = record
			change.copy(changed = changed || change.changed)
		}

	/** Deletes the stubs of [source], which may be gone already. */
	suspend fun remove(source: File): StubChange =
		locked { records -> keyOf(source)?.let { removeRecord(it, records) } ?: StubChange(changed = false) }

	/** Makes [source] outdated while keeping its stubs. */
	suspend fun invalidate(source: File) {
		locked { records -> keyOf(source)?.let { key -> records[key]?.let { records[key] = it.copy(sourceHash = "") } } }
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
	 */
	suspend fun reconcile(sources: Map<File, ArtifactScope>): StubReconciliation =
		locked { records ->
			var changed = false
			val current = sources.mapNotNull { (file, scope) -> keyOf(file)?.let { it to (file to scope) } }.toMap()
			val incomplete = HashSet<String>()
			for ((key, record) in records.toList()) {
				val (file, scope) = current[key] ?: (null to null)
				if (file == null || scope == null || !record.matches(scope, hashOf(file))) {
					val change = removeRecord(key, records)
					changed = change.changed || changed
					change.regenerate.mapNotNullTo(incomplete, ::keyOf)
				} else if (record.hasUnresolvedTypes) {
					incomplete += key
				}
			}
			changed = deleteOrphans(records) || changed
			val outdated = current.filterKeys { it !in records || it in incomplete }.values.map { (file, _) -> file }
			StubReconciliation(changed, outdated)
		}

	private suspend fun <R> locked(block: (MutableMap<String, StubRecord>) -> R): R =
		withContext(Dispatchers.IO) {
			mutex.withLock { block(records ?: readRecords().also { records = it }) }
		}

	private fun removeRecord(
		key: String,
		records: MutableMap<String, StubRecord>,
	): StubChange {
		val record = records[key] ?: return StubChange(changed = false)
		forget(key, records)
		return deleteUnowned(record.files(), records)
	}

	private fun forget(
		key: String,
		records: MutableMap<String, StubRecord>,
	) {
		Files.deleteIfExists(recordFile(key))
		records.remove(key)
	}

	private fun deleteUnowned(
		files: Set<Path>,
		records: Map<String, StubRecord>,
	): StubChange {
		if (files.isEmpty()) return StubChange(changed = false)
		var changed = false
		val shared = HashSet<Path>()
		val sharers = LinkedHashSet<File>()
		records.values.forEach { record ->
			val common = record.files().intersect(files)
			if (common.isNotEmpty()) {
				shared += common
				sharers += moduleDir.resolve(record.sourcePath).toFile()
			}
		}
		(files - shared).forEach { if (Files.deleteIfExists(it)) changed = true }
		return StubChange(changed, sharers.toList())
	}

	private fun deleteOrphans(records: Map<String, StubRecord>): Boolean {
		val owned = records.values.flatMapTo(HashSet()) { it.files() }
		var changed = false
		stubDirs().forEach { dir ->
			dir
				.toFile()
				.walkBottomUp()
				.filter { it.isFile && it.toPath() !in owned }
				.forEach { if (it.delete()) changed = true }
		}
		return changed
	}

	/** Every stub directory on disk, including those of scopes the selected variant no longer has. */
	private fun stubDirs(): List<Path> =
		completionDir
			.toFile()
			.listFiles { file -> file.isDirectory && file.name.startsWith(STUB_DIR_PREFIX) }
			.orEmpty()
			.map(File::toPath)

	private fun readRecords(): MutableMap<String, StubRecord> {
		val result = LinkedHashMap<String, StubRecord>()
		recordsDir.toFile().listFiles().orEmpty().forEach { file ->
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
	) = sourceHash == hash && this.scope == scope.key && generatorVersion == this@KotlinStubStore.generatorVersion

	private fun StubRecord.files(): Set<Path> {
		val stubDir = normalize(stubDirOf(requireNotNull(ArtifactScope.fromKey(scope)) { "Unknown scope $scope" }))
		return generatedStubs.mapTo(HashSet()) { stubPath(stubDir, it) }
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
	): Boolean {
		val file = target.toFile()
		if (file.isFile && file.readText() == content) return false
		writeAtomically(target, content)
		return true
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

		fun normalize(file: File): Path = file.toPath().toAbsolutePath().normalize()

		fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
	}
}
