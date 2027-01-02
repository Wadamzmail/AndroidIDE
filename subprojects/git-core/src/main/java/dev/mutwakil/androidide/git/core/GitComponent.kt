package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitHead
import dev.mutwakil.androidide.git.core.models.GitOperationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.JGitInternalException
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.errors.LockFailedException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Ref
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The next commit finishes these, wherever it is made. */
internal val CARRIED_ALONG = setOf(GitOperationState.MERGING, GitOperationState.CHERRY_PICKING, GitOperationState.REVERTING)

/**
 * A group of operations on one repository. JGit blocks, so every public function goes through [io] and
 * can be called from the main thread.
 */
abstract class GitComponent internal constructor(
	protected val repository: Repository,
) {
	protected val git = Git(repository)
	internal val squashing = SquashedMerge(repository)
	internal val sequence = GitSequence(repository)

	/** To be held by what changes files on disk. See [RepositoryLocks.operations]. */
	internal val operations = RepositoryLocks.of(repository).operations

	/** Runs [block] while nothing else changes files on disk. */
	internal suspend inline fun <T> whileAlone(block: () -> T): T =
		operations.withLock {
			forgetEnded()
			try {
				block()
			} finally {
				forgetEnded()
			}
		}

	/** What is staged after a squashed merge was taken back is not of it, and nothing waits for a pick that was. */
	internal fun forgetEnded() {
		sequence.forgetEnded()
		if (squashing.isKnown && operationState() == GitOperationState.NONE) squashing.clear() else squashing.keepLive()
	}

	protected val rootDir: File
		get() = repository.workTree

	/** The file of the work tree at [path], which must not lead out of it or into the data of git. */
	protected fun fileAt(path: String): File {
		val names = path.split('/')
		require(!File(path).isAbsolute && names.none { it == ".." || it.equals(Constants.DOT_GIT, ignoreCase = true) }) {
			"$path is not a file of the work tree"
		}
		return File(rootDir, path)
	}

	protected suspend fun <T> io(block: suspend CoroutineScope.() -> T): T =
		withContext(Dispatchers.IO + GitSystemConfig.unsigned()) {
			try {
				block()
			} catch (e: JGitInternalException) {
				val lock = generateSequence<Throwable>(e) { it.cause }.take(5).filterIsInstance<LockFailedException>().firstOrNull()
				throw if (lock == null) e else GitException.Locked(lock.file, e)
			} catch (e: LockFailedException) {
				throw GitException.Locked(e.file, e)
			}
		}

	/**
	 * The branch [name], local or of a remote. JGit takes a tag of the same name first. The full name of a ref that
	 * exists is always that one, although a branch can be called `refs/tags/name`.
	 */
	protected fun branchRef(name: String): Ref? {
		if (isFullName(name)) return repository.exactRef(name).takeIf { name.startsWith(Constants.R_HEADS) || name.startsWith(Constants.R_REMOTES) }
		return repository.exactRef(Constants.R_HEADS + name) ?: repository.exactRef(Constants.R_REMOTES + name)
	}

	protected fun isFullName(name: String): Boolean = name.startsWith(Constants.R_REFS) && repository.exactRef(name) != null

	/** The commit of a branch, a tag, a hash or anything else that git takes. A whole hash is always that of a commit. */
	protected fun resolveCommit(revision: String): ObjectId =
		repository.resolve("${if (ObjectId.isId(revision)) revision else branchRef(revision)?.name ?: revision}^{commit}") ?: throw GitException.UnknownRevision(revision)

	/**
	 * The [revision] for commands of JGit, which takes even a whole hash for a branch if one is called like it.
	 * A hash means the same in capitals, or with a single one, and the first of these is taken that no ref is
	 * called like.
	 */
	protected fun exact(revision: String): String {
		if (!ObjectId.isId(revision)) return revision
		val spellings =
			sequenceOf(revision, revision.uppercase()) +
				revision.indices.asSequence().map { revision.replaceRange(it, it + 1, revision[it].uppercase()) }
		return spellings.firstOrNull { repository.findRef(it) == null } ?: throw GitException.UnknownRevision(revision)
	}

	/** What is checked out now. */
	protected fun head() = GitHead(repository.fullBranch?.takeIf { it.startsWith(Constants.R_HEADS) }, repository.resolve(Constants.HEAD)?.name)

	protected fun identityOf(author: GitAuthor?): PersonIdent =
		if (author == null || author.name.isBlank() || author.email.isBlank()) {
			PersonIdent(repository)
		} else {
			PersonIdent(author.name, author.email)
		}

	/** The paths that the index has a different content for than the last commit has. */
	protected fun stagedPaths(): Set<String> {
		val head = repository.resolve(Constants.HEAD)
		val index = repository.readDirCache()
		val paths = LinkedHashSet<String>()
		TreeWalk(repository).use { walk ->
			walk.isRecursive = true
			if (head == null) {
				walk.addTree(EmptyTreeIterator())
			} else {
				RevWalk(repository).use { walk.addTree(it.parseCommit(head).tree) }
			}
			walk.addTree(DirCacheIterator(index))
			walk.filter = TreeFilter.ANY_DIFF
			while (walk.next()) paths += walk.pathString
		}
		return paths
	}

	/**
	 * Makes [paths] what they are in the last commit, in the index and on disk. A file that the last commit
	 * does not have leaves the index, and the disk too if [deleteAdded].
	 */
	protected fun restoreToHead(
		paths: Collection<String>,
		deleteAdded: Boolean,
	) {
		if (paths.isEmpty()) return
		val head = repository.resolve(Constants.HEAD)
		val (inHead, added) = paths.distinct().partition { head != null && existsIn(head, it) }
		// JGit takes a submodule for a file when it checks out a path. Git leaves its directory alone too
		val (submodules, files) = inHead.partition { modeIn(head, it) == FileMode.GITLINK }
		checkNothingInTheWay(files, if (deleteAdded) added.toSet() else emptySet(), submodules)

		if (head != null) {
			git.reset().setRef(Constants.HEAD).also { command -> paths.forEach(command::addPath) }.call()
		} else {
			git.rm().setCached(true).also { command -> paths.forEach(command::addFilepattern) }.call()
		}
		// Before the others come back, as both can be the same file where the case of names does not matter
		if (deleteAdded) added.forEach { deleteWithEmptyParents(fileAt(it)) }
		if (files.isNotEmpty()) git.checkout().addPaths(files).call()
		for (path in submodules) fileAt(path).mkdirs()
	}

	protected fun copy(
		from: File,
		to: File,
	) {
		to.parentFile?.mkdirs()
		Files.copy(from.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
	}

	/** Deletes links and not what they lead to, which `deleteRecursively` does not. */
	protected fun deleteTree(directory: File) {
		runCatching {
			Files.walk(directory.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
		}
	}

	/** Takes changes of files that the last commit has out of the index, and leaves the disk alone. */
	protected fun unstage(paths: Collection<String>) {
		val head = repository.resolve(Constants.HEAD) ?: return
		val known = paths.filter { existsIn(head, it) }
		if (known.isNotEmpty()) git.reset().setRef(Constants.HEAD).also { command -> known.forEach(command::addPath) }.call()
	}

	/** Makes [path] what the last commit has in the index, so that it leaves it if the commit does not have it. */
	protected fun resetInIndex(path: String) {
		if (repository.resolve(Constants.HEAD) == null) {
			git.rm().setCached(true).addFilepattern(path).call()
		} else {
			git.reset().setRef(Constants.HEAD).addPath(path).call()
		}
	}

	protected fun existsIn(
		commit: ObjectId,
		path: String,
	): Boolean = modeIn(commit, path) != null

	protected fun modeIn(
		commit: ObjectId,
		path: String,
	): FileMode? =
		RevWalk(repository).use { walk ->
			TreeWalk.forPath(repository, path, walk.parseCommit(commit).tree)?.use { it.getFileMode(0) }
		}

	/** Refuses to write files at [paths] and directories of [submodules] if others would be deleted for that. */
	protected fun checkNothingInTheWay(
		paths: Collection<String>,
		removable: Set<String> = emptySet(),
		submodules: Collection<String> = emptyList(),
	) {
		val inTheWay = paths.flatMapTo(LinkedHashSet()) { inTheWayOf(it, removable) }
		submodules.mapNotNullTo(inTheWay) { aboveInTheWayOf(it)?.takeIf { above -> above !in removable } }
		if (inTheWay.isNotEmpty()) throw GitException.FilesInTheWay(inTheWay.toList())
	}

	/**
	 * The files that would be lost if one is written at [path]: one where a directory has to be, and those in a
	 * directory where the file has to be. Those that are [removable] do not count, and neither does one at [path].
	 */
	protected fun inTheWayOf(
		path: String,
		removable: Set<String>,
	): List<String> {
		aboveInTheWayOf(path)?.let { return listOf(it) - removable }
		val file = fileAt(path).toPath()
		if (!isDirectory(file)) return emptyList()
		return Files.walk(file).use { files ->
			files
				.filter { !isDirectory(it) }
				.map { it.toFile().toRelativeString(rootDir).replace(File.separatorChar, '/') }
				.filter { it !in removable }
				.toList()
		}
	}

	/** What is above [path] and is no directory of the work tree, as a file or a link. If it is a link, all below is elsewhere. */
	private fun aboveInTheWayOf(path: String): String? =
		generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
			.takeWhile { it.isNotEmpty() }
			.lastOrNull { fileAt(it).toPath().let { file -> isThere(file) && !isDirectory(file) } }

	/** Whether there is anything at [file], also a link that leads nowhere. */
	protected fun isThere(file: Path): Boolean = Files.exists(file, LinkOption.NOFOLLOW_LINKS)

	private fun isDirectory(file: Path): Boolean = Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)

	/**
	 * Deletes [file], and the directories that have nothing else in them, as git does. Of a symbolic link only
	 * the link is deleted. A directory is left, as only a submodule or another repository can be one here.
	 */
	protected fun deleteWithEmptyParents(file: File) {
		if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return
		if (deleteFile(file)) deleteEmptyParents(file)
	}

	/** Deletes the directories above [file] that have nothing in them. */
	protected fun deleteEmptyParents(file: File) {
		var parent = file.parentFile
		while (parent != null && parent != rootDir && parent.list()?.isEmpty() == true) {
			if (!parent.delete()) return
			parent = parent.parentFile
		}
	}

	/** Whether a directory above [file] is a symbolic link, so that the file is not one of the work tree. */
	protected fun isBehindLink(file: File): Boolean =
		generateSequence(file.parentFile) { it.parentFile }
			.takeWhile { it != rootDir }
			.any { Files.isSymbolicLink(it.toPath()) }

	/** Deletes a file or a link of the work tree, never what a link leads to. Returns false if there is none. */
	protected fun deleteFile(file: File): Boolean =
		try {
			!isBehindLink(file) && Files.deleteIfExists(file.toPath())
		} catch (_: IOException) {
			throw GitException.CannotDelete(file)
		}

	/** Runs what JGit also stages without that. It leaves the index locked if a file cannot be written. */
	protected fun withCopyOfIndex(block: (Git) -> Unit) {
		val index = File.createTempFile("copied-index", null, repository.directory)
		try {
			if (repository.indexFile.exists()) repository.indexFile.copyTo(index, overwrite = true) else index.delete()
			FileRepositoryBuilder()
				.setGitDir(repository.directory)
				.setWorkTree(rootDir)
				.setIndexFile(index)
				.build()
				.use { block(Git(it)) }
		} finally {
			index.delete()
			File(index.path + Constants.LOCK_SUFFIX).delete()
		}
	}

	protected fun conflictingPaths(): List<String> {
		val index = repository.readDirCache()
		return (0 until index.entryCount)
			.map(index::getEntry)
			.filter { it.stage != 0 }
			.map { it.pathString }
			.distinct()
	}

	/**
	 * Puts our version of conflicting files that are not text on the disk, or theirs if we deleted the file, as
	 * git does. JGit leaves an empty file there. The files that were in conflict [before] can be empty on purpose.
	 */
	protected fun restoreBinaryConflicts(before: Collection<String> = emptyList()) {
		val index = repository.readDirCache()
		val versions =
			(0 until index.entryCount)
				.map(index::getEntry)
				.filter { it.stage >= DirCacheEntry.STAGE_2 }
				.groupBy { it.pathString }
				.minus(before.toSet())
		for ((path, entries) in versions) {
			val file = fileAt(path)
			val isEmptyFile = Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() == 0L
			if (isEmptyFile && !isBehindLink(file)) file.writeBytes(repository.open(entries.minBy { it.stage }.objectId).bytes)
		}
	}

	/** Whether tracked files have changes that are not committed. */
	protected fun hasLocalChanges(): Boolean = git.status().call().hasUncommittedChanges()

	/** Leaves a merge, cherry-pick or revert that is not finished. */
	protected fun clearOperationState() {
		repository.writeMergeHeads(null)
		repository.writeMergeCommitMsg(null)
		repository.writeCherryPickHead(null)
		repository.writeRevertHead(null)
		repository.writeSquashCommitMsg(null)
		squashing.clear()
	}

	/** Changes with each commit that a rebase takes, also if it stops at two of them one after the other. */
	protected fun rebaseStop(): String? {
		// Those of the steps that are done, and the number of the next patch
		val files = listOf("rebase-merge/done", "rebase-apply/next").map { File(repository.directory, it) }
		val done = files.firstOrNull { it.isFile }?.readBytes() ?: return null
		return "${done.size} ${done.contentHashCode()} ${repository.resolve(Constants.HEAD)?.name}"
	}

	protected fun operationState(): GitOperationState =
		when (repository.repositoryState) {
			RepositoryState.MERGING, RepositoryState.MERGING_RESOLVED -> GitOperationState.MERGING

			RepositoryState.CHERRY_PICKING, RepositoryState.CHERRY_PICKING_RESOLVED -> GitOperationState.CHERRY_PICKING

			RepositoryState.REVERTING, RepositoryState.REVERTING_RESOLVED -> GitOperationState.REVERTING

			RepositoryState.REBASING, RepositoryState.REBASING_REBASING, RepositoryState.REBASING_INTERACTIVE,
			RepositoryState.REBASING_MERGE, RepositoryState.APPLY,
			-> GitOperationState.REBASING

			// Nothing is left of one that was taken back elsewhere
			else -> if (squashing.merged() != null && (conflictingPaths().isNotEmpty() || stagedPaths().isNotEmpty())) GitOperationState.MERGING else GitOperationState.NONE
		}
}
