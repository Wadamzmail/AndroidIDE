package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.slf4j.LoggerFactory
import java.io.File

/**
 * JGit-based implementation of the [GitRepository] interface, for the repository that has [directory] in it.
 */
class JGitRepository(
	directory: File,
) : GitRepository {
	companion object {
		private const val CONFIG_SECTION_COTG = "cotg"
		private const val CONFIG_KEY_WATERMARK = "commit-watermark"

		/** [directory], or the first one above it that has a repository. JGit would guess it from where the data is, which a `.git` file can lead away from. */
		private fun rootOf(directory: File): File =
			generateSequence(directory.absoluteFile) { it.parentFile }
				.firstOrNull { root ->
					File(root, Constants.DOT_GIT).exists() &&
						FileRepositoryBuilder().apply { root.parentFile?.let(::addCeilingDirectory) }.findGitDir(root).gitDir != null
				}
				?: directory
	}

	/** The root of the repository, which can be above the directory that it was opened for. */
	override val rootDir: File = rootOf(directory)

	private val log = LoggerFactory.getLogger(JGitRepository::class.java)
	private val configMutex = Mutex()

	private val repository: Repository =
		FileRepositoryBuilder()
			.setWorkTree(rootDir)
			.findGitDir(rootDir)
			.build()

	private val git: Git = Git(repository)

	override val history = GitHistory(repository)
	override val stashes = GitStashes(repository, history)
	override val branches = GitBranches(repository, stashes)
	override val workTree = GitWorkTree(repository)
	override val integration = GitIntegration(repository, stashes)
	override val remotes = GitRemotes(repository, integration, stashes)

	override val gitDir: File
		get() = repository.directory ?: File(rootDir, ".git")

	override suspend fun getStatus(): GitStatus =
		withContext(Dispatchers.IO) {
			val stop = workTree.stop()
			val jgitStatus = git.status().call()

			val staged = mutableListOf<FileChange>()
			val unstaged = mutableListOf<FileChange>()
			val untracked = mutableListOf<FileChange>()
			val conflicted = mutableListOf<FileChange>()

			// Track unique paths to avoid duplicates across categories
			// Priority: Conflicted > Staged > Unstaged > Untracked
			val processedPaths = mutableSetOf<String>()

			// 1. Conflicted (Highest Priority)
			jgitStatus.conflicting.forEach {
				if (processedPaths.add(it)) {
					conflicted.add(FileChange(it, ChangeType.CONFLICTED))
				}
			}

			// 2. Staged files (Added, Changed, Removed)
			val stagedAdded = jgitStatus.added.toMutableSet()
			val stagedRemoved = jgitStatus.removed.toMutableSet()
			val stagedRenames = mutableMapOf<String, String>()

			stagedAdded.forEach { addedPath ->
				val matchingRemoved =
					stagedRemoved.find { it.equals(addedPath, ignoreCase = true) && it != addedPath }
				if (matchingRemoved != null) {
					stagedRenames[addedPath] = matchingRemoved
				}
			}
			stagedRenames.forEach { (newPath, oldPath) ->
				stagedAdded.remove(newPath)
				stagedRemoved.remove(oldPath)
				if (processedPaths.add(newPath)) {
					processedPaths.add(oldPath)
					staged.add(FileChange(path = newPath, type = ChangeType.RENAMED, oldPath = oldPath))
				}
			}

			stagedAdded.forEach { if (processedPaths.add(it)) staged.add(FileChange(it, ChangeType.ADDED)) }
			jgitStatus.changed.forEach { if (processedPaths.add(it)) staged.add(FileChange(it, ChangeType.MODIFIED)) }
			stagedRemoved.forEach { if (processedPaths.add(it)) staged.add(FileChange(it, ChangeType.DELETED)) }

			// 3. Unstaged files (Modified, Missing) & Untracked
			val missingSet = jgitStatus.missing.toMutableSet()
			val untrackedSet = jgitStatus.untracked.toMutableSet()
			val unstagedRenames = mutableMapOf<String, String>()

			untrackedSet.forEach { untrackedPath ->
				val matchingMissing =
					missingSet.find { it.equals(untrackedPath, ignoreCase = true) && it != untrackedPath }
				if (matchingMissing != null) {
					unstagedRenames[untrackedPath] = matchingMissing
				}
			}
			unstagedRenames.forEach { (newPath, oldPath) ->
				untrackedSet.remove(newPath)
				missingSet.remove(oldPath)
				if (processedPaths.add(newPath)) {
					processedPaths.add(oldPath)
					unstaged.add(FileChange(path = newPath, type = ChangeType.RENAMED, oldPath = oldPath))
				}
			}

			// Filter out ghost missing entries where the file exists on disk with different casing
			// (e.g. after a case-only folder/file rename was committed externally or via terminal)
			if (missingSet.isNotEmpty()) {
				val dirCache = repository.readDirCache()
				val trackedPaths = (0 until dirCache.entryCount).map { dirCache.getEntry(it).pathString }

				missingSet.removeAll { missingPath ->
					val counterpart =
						trackedPaths.find {
							it.equals(missingPath, ignoreCase = true) && it != missingPath
						}
					if (counterpart != null && File(rootDir, counterpart).exists()) {
						true
					} else {
						val realCasing = findRealCasingOnDisk(rootDir, missingPath)
						realCasing != null && realCasing != missingPath
					}
				}
			}

			jgitStatus.modified.forEach { if (processedPaths.add(it)) unstaged.add(FileChange(it, ChangeType.MODIFIED)) }
			missingSet.forEach { if (processedPaths.add(it)) unstaged.add(FileChange(it, ChangeType.DELETED)) }

			// 4. Untracked files
			untrackedSet.forEach { if (processedPaths.add(it)) untracked.add(FileChange(it, ChangeType.UNTRACKED)) }

			val isClean = staged.isEmpty() && unstaged.isEmpty() && untracked.isEmpty() && conflicted.isEmpty()

			GitStatus(
				isClean = isClean,
				hasConflicts = conflicted.isNotEmpty(),
				state = workTree.state(),
				staged = staged,
				unstaged = unstaged,
				untracked = untracked,
				conflicted = conflicted,
				isOfSquash = conflicted.isNotEmpty() && workTree.hasConflictsOfSquash(),
				// Not known if the rebase went on meanwhile, as the conflicts can be those of the stop before
				stop = stop.takeIf { it == workTree.stop() },
			)
		}

	override suspend fun renamePath(
		oldFile: File,
		newFile: File,
	): Boolean =
		withContext(Dispatchers.IO) {
			val oldRel = oldFile.toRelativeString(rootDir).replace('\\', '/')
			val newRel = newFile.toRelativeString(rootDir).replace('\\', '/')
			if (oldRel == newRel || oldRel.startsWith("..") || newRel.startsWith("..")) {
				return@withContext false
			}

			val dirCache = repository.readDirCache()
			val oldPrefix = "$oldRel/"
			val newPrefix = "$newRel/"

			val entriesToRemove = mutableSetOf<String>()
			for (i in 0 until dirCache.entryCount) {
				val path = dirCache.getEntry(i).pathString
				if (path == oldRel ||
					path.startsWith(oldPrefix) ||
					path.equals(oldRel, ignoreCase = true) ||
					path.startsWith(oldPrefix, ignoreCase = true) ||
					path.equals(newRel, ignoreCase = true) ||
					path.startsWith(newPrefix, ignoreCase = true)
				) {
					entriesToRemove.add(path)
				}
			}

			if (entriesToRemove.isEmpty()) {
				return@withContext false
			}

			val rmCommand = git.rm().setCached(true)
			entriesToRemove.forEach { rmCommand.addFilepattern(it) }
			rmCommand.call()

			if (newFile.exists()) {
				val addCommand = git.add()
				addCommand.addFilepattern(newRel)
				addCommand.call()
			}

			true
		}

	override suspend fun isCommitWatermarkEnabled(): Boolean =
		withContext(Dispatchers.IO) {
			configMutex.withLock {
				repository.config.load()
				repository.config.getBoolean(CONFIG_SECTION_COTG, null, CONFIG_KEY_WATERMARK, true)
			}
		}

	override suspend fun setCommitWatermarkEnabled(enabled: Boolean) =
		withContext(Dispatchers.IO) {
			configMutex.withLock {
				repository.changeConfig { setBoolean(CONFIG_SECTION_COTG, null, CONFIG_KEY_WATERMARK, enabled) }
			}
		}

	internal fun findRealCasingOnDisk(
		rootDir: File,
		relativePath: String,
	): String? {
		val segments = relativePath.split('/').filter { it.isNotEmpty() }
		if (segments.isEmpty()) return null

		var current = rootDir
		val realSegments = ArrayList<String>(segments.size)

		for (segment in segments) {
			val direct = File(current, segment)
			if (direct.exists()) {
				val children = current.list()
				val exactOnDisk = children?.find { it == segment }
				if (exactOnDisk != null) {
					realSegments.add(exactOnDisk)
					current = direct
					continue
				}
				val caseMatch = children?.find { it.equals(segment, ignoreCase = true) }
				if (caseMatch != null) {
					realSegments.add(caseMatch)
					current = File(current, caseMatch)
					continue
				}
			}

			val children = current.list() ?: return null
			val caseMatch = children.find { it.equals(segment, ignoreCase = true) } ?: return null
			realSegments.add(caseMatch)
			current = File(current, caseMatch)
		}

		return if (current.isFile) realSegments.joinToString("/") else null
	}

	override fun close() {
		repository.close()
		git.close()
	}
}
