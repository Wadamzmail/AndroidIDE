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

import dev.mutwakil.androidide.projects.api.ModuleProject
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Owns the generated Java source files and their metadata for one Gradle module.
 *
 * The Kotlin analysis layer supplies [generatedStubs] after successfully analyzing a saved
 * Kotlin source. This class deliberately does not perform Analysis API work: it only persists
 * the result, tracks source ownership, and reconciles stale output on an IO dispatcher.
 */
class KotlinStubManager(
    private val module: ModuleProject,
) {
    private val projectRoot = File(module.projectDirPath).toPath().toAbsolutePath().normalize()
    private val stubsRoot = module.getJavaStubsSourceDir().toPath().toAbsolutePath().normalize()
    private val metadataRoot = projectRoot.resolve(".idea/completion/metadata/kotlin")
    private val gson = Gson()
    private val lock = locks.computeIfAbsent(projectRoot) { Any() }

    /**
     * Replaces all stubs generated from [sourceFile].
     *
     * Keys in [generatedStubs] are paths relative to the stubs root, using '/' separators.
     * The source hash is calculated from the saved file, not from editor-buffer text.
     */
    suspend fun update(
        sourceFile: File,
        generatedStubs: Map<String, String>,
    ) = withContext(Dispatchers.IO) {
        synchronized(lock) {
        val source = requireSourcePath(sourceFile)
        require(Files.isRegularFile(source)) { "Kotlin source does not exist: $source" }

        val sourcePath = projectRoot.relativize(source).toString().replace(File.separatorChar, '/')
        val sourceHash = sha256(Files.readAllBytes(source))
        val newPaths = generatedStubs.keys.map(::safeStubPath).toSet()
        require(newPaths.size == generatedStubs.size) { "Generated stub paths must be unique after normalization" }
        val metadataFile = metadataFileFor(sourcePath)
        val previous = readMetadata(metadataFile)

        // Stage every output before replacing any existing stub. Metadata is committed last,
        // so an interrupted generation never advertises a partially generated set as current.
        val staged = mutableListOf<Pair<Path, Path>>()
        try {
            generatedStubs.forEach { (relativePath, contents) ->
                val target = stubsRoot.resolve(safeStubPath(relativePath))
                staged += target to stageFile(target, contents)
            }
            staged.forEach { (target, temporary) -> moveReplacing(temporary, target) }
            val metadata = KotlinStubMetadata(
                sourcePath,
                sourceHash,
                newPaths.map { it.toString().replace(File.separatorChar, '/') }.sorted(),
            )
            writeAtomically(metadataFile, gson.toJson(metadata))

            val obsolete = previous?.generatedStubs.orEmpty().map(::safeStubPath).toSet() - newPaths
            deleteUnownedStubs(obsolete)
        } finally {
            staged.forEach { (_, temporary) -> Files.deleteIfExists(temporary) }
        }
        }
    }

    /** Removes all generated stubs owned by [sourceFile], if its metadata is present. */
    suspend fun remove(sourceFile: File) = withContext(Dispatchers.IO) {
        synchronized(lock) {
        val source = sourceFile.toPath().toAbsolutePath().normalize()
        if (!source.startsWith(projectRoot)) return@withContext
        val sourcePath = projectRoot.relativize(source).toString().replace(File.separatorChar, '/')
        val metadataFile = metadataFileFor(sourcePath)
        val metadata = readMetadata(metadataFile) ?: return@withContext
        Files.deleteIfExists(metadataFile)
        deleteUnownedStubs(metadata.generatedStubs.map(::safeStubPath).toSet())
        }
    }

    /**
     * Removes stale metadata and stubs. A source is stale when it is outside the supplied Kotlin
     * source roots, no longer exists, or its saved content hash no longer matches the metadata.
     */
    suspend fun reconcile(sourceRoots: Collection<File>) = withContext(Dispatchers.IO) {
        synchronized(lock) {
        if (!Files.isDirectory(metadataRoot)) return@synchronized
        val roots = sourceRoots.map { it.toPath().toAbsolutePath().normalize() }
        Files.list(metadataRoot).use { files ->
            files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                .forEach { metadataFile ->
                    val metadata = readMetadata(metadataFile) ?: return@forEach
                    val source = projectRoot.resolve(metadata.sourcePath).normalize()
                    val belongsToRoot = source.startsWith(projectRoot) && roots.any { source.startsWith(it) }
                    val valid = belongsToRoot && Files.isRegularFile(source) &&
                        runCatching { sha256(Files.readAllBytes(source)) == metadata.sourceHash }.getOrDefault(false)
                    if (!valid) {
                        Files.deleteIfExists(metadataFile)
                        deleteUnownedStubs(metadata.generatedStubs.map(::safeStubPath).toSet())
                    }
                }
        }
        }
    }

    private fun requireSourcePath(sourceFile: File): Path {
        val source = sourceFile.toPath().toAbsolutePath().normalize()
        require(source.startsWith(projectRoot)) { "Kotlin source is outside module: $source" }
        require(source.fileName.toString().endsWith(".kt")) { "Only .kt files produce Java stubs: $source" }
        return source
    }

    private fun safeStubPath(relativePath: String): Path {
        val path = Paths.get(relativePath).normalize()
        require(relativePath.isNotBlank() && !path.isAbsolute && path.nameCount > 0 && !path.startsWith(Paths.get(".."))) {
            "Stub path must be relative to the stubs directory: $relativePath"
        }
        require(path.fileName.toString().endsWith(".java")) { "Stub must be a .java file: $relativePath" }
        return path
    }

    private fun metadataFileFor(sourcePath: String): Path =
        metadataRoot.resolve("${sha256(sourcePath.toByteArray(Charsets.UTF_8))}.json")

    private fun readMetadata(file: Path): KotlinStubMetadata? {
        if (!Files.isRegularFile(file)) return null
        return try {
            gson.fromJson(String(Files.readAllBytes(file), Charsets.UTF_8), KotlinStubMetadata::class.java)
                ?.takeIf {
                    it.schemaVersion == KotlinStubMetadata.SCHEMA_VERSION &&
                        it.sourcePath.isNotBlank() &&
                        Paths.get(it.sourcePath).fileName.toString().endsWith(".kt") &&
                        !Paths.get(it.sourcePath).isAbsolute &&
                        !Paths.get(it.sourcePath).normalize().startsWith(Paths.get("..")) &&
                        it.generatedStubs.all { path -> runCatching { safeStubPath(path) }.isSuccess }
                }
        } catch (error: Exception) {
            logger.warn("Ignoring invalid Kotlin stub metadata: {}", file, error)
            null
        }
    }

    private fun deleteUnownedStubs(paths: Set<Path>) {
        if (paths.isEmpty()) return
        val stillOwned = mutableSetOf<String>()
        if (Files.isDirectory(metadataRoot)) {
            Files.list(metadataRoot).use { files ->
                files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                    .forEach { file -> readMetadata(file)?.generatedStubs?.let(stillOwned::addAll) }
            }
        }
        paths.forEach { path ->
            val relative = path.toString().replace(File.separatorChar, '/')
            if (relative !in stillOwned) {
                val target = stubsRoot.resolve(path).normalize()
                if (target.startsWith(stubsRoot)) Files.deleteIfExists(target)
            }
        }
    }

    private fun stageFile(target: Path, contents: String): Path {
        Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(target.parent, ".${target.fileName}.", ".tmp")
        try {
            Files.write(temporary, contents.toByteArray(Charsets.UTF_8))
            return temporary
        } catch (error: Throwable) {
            Files.deleteIfExists(temporary)
            throw error
        }
    }

    private fun writeAtomically(target: Path, contents: String) {
        Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(target.parent, ".${target.fileName}.", ".tmp")
        try {
            Files.write(temporary, contents.toByteArray(Charsets.UTF_8))
            moveReplacing(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun moveReplacing(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class KotlinStubMetadata(
        val sourcePath: String,
        val sourceHash: String,
        val generatedStubs: List<String>,
        val schemaVersion: Int = SCHEMA_VERSION,
    ) {
        companion object {
            const val SCHEMA_VERSION = 1
        }
    }

    private companion object {
        private val logger = LoggerFactory.getLogger(KotlinStubManager::class.java)
        private val locks = java.util.concurrent.ConcurrentHashMap<Path, Any>()
    }
}
