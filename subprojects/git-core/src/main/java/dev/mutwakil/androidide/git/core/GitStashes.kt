package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitStash
import dev.mutwakil.androidide.git.core.models.GitVersion
import kotlinx.coroutines.CancellationException
import org.eclipse.jgit.api.errors.JGitInternalException
import org.eclipse.jgit.api.errors.StashApplyFailureException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.merge.ThreeWayMerger
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Changes that are put aside. */
class GitStashes internal constructor(
	repository: Repository,
	private val history: GitHistory,
) : GitComponent(repository) {
	private companion object {
		const val OPERATION_MESSAGE = "Uncommitted changes before an operation"
		const val PENDING_FILE = "ANDROIDIDE_AUTOSTASH"
		const val LEFT = "left "

		/** In place of the hash while the stash is made, before the one that was the last. The app can be closed right after that. */
		const val UNKNOWN = "after:"
	}

	private val locks = RepositoryLocks.of(repository)

	/**
	 * A stash that was made for an operation. The app can be closed before it is restored, so they are kept in a
	 * file, the last one at the end. To be used under the lock of the stashes.
	 *
	 * @property isLeft Whether the operation is over, and could not restore it
	 */
	private data class OperationStash(
		val hash: String,
		val isLeft: Boolean,
	)

	private var operationStashes: List<OperationStash>
		get() =
			if (!pendingFile.exists()) {
				emptyList()
			} else {
				pendingFile.readLines().filter { it.isNotBlank() }.map { OperationStash(it.removePrefix(LEFT).trim(), it.startsWith(LEFT)) }
			}
		set(value) =
			if (value.isEmpty()) {
				Files.deleteIfExists(pendingFile.toPath()).let {}
			} else {
				pendingFile.writeText(value.joinToString("") { (if (it.isLeft) LEFT else "") + it.hash + "\n" })
			}

	/** The hash of the stash that an operation will restore when it is over. */
	private val pending: String?
		get() = operationStashes.lastOrNull { !it.isLeft }?.hash

	private val pendingFile: File
		get() = File(repository.directory, PENDING_FILE)

	private fun forget(hash: String) {
		operationStashes = operationStashes.filter { it.hash != hash }
	}

	/** The operation of the [pending] stash is over. */
	private fun leavePending() {
		findUnknown()
		operationStashes = operationStashes.map { it.copy(isLeft = true) }
	}

	/** Finds the stash that was made when the app was closed before its hash was written, if it was made. */
	private fun findUnknown() {
		val (unknown, known) = operationStashes.partition { it.hash.startsWith(UNKNOWN) }
		if (unknown.isEmpty()) return
		// The newest first
		val stashes = git.stashList().call().map { it.name }
		val found =
			unknown.mapNotNull { stash ->
				val last = stash.hash.removePrefix(UNKNOWN)
				val made = if (last.isEmpty()) stashes else stashes.takeWhile { it != last }
				made.lastOrNull { hash -> known.none { it.hash == hash } && isOfOperation(hash) }
			}
		operationStashes = known + found.map { OperationStash(it, isLeft = true) }
	}

	/** Runs [block] while no other operation checks something out, or has changes stashed that it will restore. */
	internal suspend fun <T> alone(block: suspend () -> T): T = whileAlone { block() }

	suspend fun list(): List<GitStash> = io { listNow() }

	private fun listNow(): List<GitStash> {
		// The log has them from the oldest to the newest, and is what JGit makes the list of
		val times = repository.getReflogReader(Constants.R_STASH)?.reverseEntries.orEmpty().map { it.who.`when`.time }
		val entries = git.stashList().call().mapIndexed { index, commit -> Triple(index, commit, times.getOrElse(index) { 0 }) }
		val copies = entries.groupingBy { (_, commit, storedAt) -> commit.name to storedAt }.eachCount()
		val counts = HashMap<Pair<String, Long>, Int>()
		return entries
			.asReversed()
			.map { (index, commit, storedAt) ->
				GitStash(
					index = index,
					hash = commit.name,
					message = commit.shortMessage,
					timestamp = commit.committerIdent.`when`.time,
					storedAt = storedAt,
					occurrence = counts.merge(commit.name to storedAt, 1, Int::plus)!!,
					copies = copies.getValue(commit.name to storedAt),
				)
			}.asReversed()
	}

	/** Puts the local changes aside. Returns false if there are none. */
	suspend fun create(
		message: String? = null,
		includeUntracked: Boolean = false,
	): Boolean =
		io {
			exclusively {
				// JGit would forget it
				if (operationState() in CARRIED_ALONG) throw GitException.OperationUnfinished()
				stash(message, includeUntracked) != null
			}
		}

	/** Returns the hash of the new stash, or null if there was nothing to put aside. */
	private fun stash(
		message: String?,
		includeUntracked: Boolean,
	): String? {
		val command = git.stashCreate().setIncludeUntracked(includeUntracked)
		if (!message.isNullOrBlank()) {
			command.setWorkingDirectoryMessage("On {0}: ${escapeFormat(message)}")
		}
		return synchronized(locks.stashes) { command.call()?.name }
	}

	/** JGit takes the message for a pattern of [java.text.MessageFormat]. */
	private fun escapeFormat(message: String): String {
		val text = message.replace("'", "''")
		return if ('{' in text || '}' in text) "'$text'" else text
	}

	/**
	 * Restores the changes of the stash [hash], and deletes it if [drop] and nothing conflicts. The result has the
	 * conflicts, or is [GitResult.LocalChanges] if nothing was restored. What was staged is only staged again for
	 * a stash that an operation made, as the user did not choose to put that aside. If it cannot be, the stash
	 * stays, and the result is [GitResult.StashNotRestored] although the files are restored.
	 */
	suspend fun apply(
		hash: String,
		drop: Boolean = false,
	): GitResult =
		io {
			exclusively { applyNow(hash, drop) }
		}

	/** Does the same with [stash], and nothing if it is to be dropped and is not in the list any more. */
	suspend fun apply(
		stash: GitStash,
		drop: Boolean = false,
	): GitResult =
		io {
			exclusively { applyNow(stash.hash, drop, stash) }
		}

	/** Refuses to run [block] during an operation, or while a patch is applied, which would take back what it does. */
	private inline fun <T> exclusively(block: () -> T): T {
		if (!operations.tryLock()) throw GitException.OperationUnfinished()
		try {
			forgetEnded()
			return block()
		} finally {
			operations.unlock()
		}
	}

	private fun applyNow(
		hash: String,
		drop: Boolean,
		chosen: GitStash? = null,
	): GitResult {
		synchronized(locks.stashes) {
			if (drop && hash == reserved(isLocked = false)) throw GitException.OperationUnfinished()
			// Before anything is restored
			if (drop) indexOf(hash, chosen)
			val unresolved = conflictingPaths()
			if (unresolved.isNotEmpty()) throw GitException.UnresolvedConflicts(unresolved)
			val inTheWay = inTheWayOf(filesOf(hash))
			if (inTheWay.isNotEmpty()) return GitResult.LocalChanges(inTheWay)
			val hadStaged = isOfOperation(hash)
			val withIndex = hadStaged && canStageAgain(hash)
			if (!restore(hash, withIndex)) {
				val conflicts = conflictingPaths()
				return if (conflicts.isEmpty()) GitResult.LocalChanges(emptyList()) else GitResult.Conflicts(conflicts)
			}
			if (hadStaged && !withIndex) return GitResult.StashNotRestored(hash, OPERATION_MESSAGE, GitResult.Done)
			if (drop) dropNow(hash, chosen)
		}
		return GitResult.Done
	}

	private fun isOfOperation(hash: String): Boolean =
		RevWalk(repository).use { it.parseCommit(resolveCommit(hash)).shortMessage.endsWith(": $OPERATION_MESSAGE") }

	/**
	 * Whether what was staged can be staged again on the last commit. JGit only finds that it cannot after it
	 * wrote the files.
	 */
	private fun canStageAgain(hash: String): Boolean =
		RevWalk(repository).use { walk ->
			val stash = walk.parseCommit(resolveCommit(hash))
			val merger = MergeStrategy.RECURSIVE.newMerger(repository, true) as ThreeWayMerger
			merger.setBase(stash.getParent(0))
			merger.merge(resolveCommit(Constants.HEAD), stash.getParent(1))
		}

	/** The files that a stash has another version of than the commit that it was made on. */
	private class StashedFiles(
		val written: Set<String>,
		val deleted: Set<String>,
		/** They were not tracked. JGit writes them after the others, whatever is there. */
		val untracked: Set<String>,
	)

	private fun filesOf(hash: String): StashedFiles =
		RevWalk(repository).use { walk ->
			val stash = walk.parseCommit(resolveCommit(hash))
			val written = LinkedHashSet<String>()
			val deleted = HashSet<String>()
			TreeWalk(repository).use { files ->
				files.isRecursive = true
				files.filter = TreeFilter.ANY_DIFF
				files.addTree(walk.parseCommit(stash.getParent(0)).tree)
				files.addTree(stash.tree)
				while (files.next()) {
					when (files.getFileMode(1)) {
						FileMode.MISSING -> deleted += files.pathString
						FileMode.GITLINK -> {}
						else -> written += files.pathString
					}
				}
			}
			val untracked = LinkedHashSet<String>()
			if (stash.parentCount > 2) {
				TreeWalk(repository).use { files ->
					files.isRecursive = true
					files.addTree(walk.parseCommit(stash.getParent(2)).tree)
					while (files.next()) untracked += files.pathString
				}
			}
			StashedFiles(written, deleted, untracked)
		}

	/**
	 * The files on disk that git does not have, and that would be lost to those of a stash. JGit deletes some of
	 * them, and only finds that it cannot replace others after it restored a part.
	 */
	private fun inTheWayOf(files: StashedFiles): List<String> {
		val index = repository.readDirCache()
		val removable = files.deleted.filterTo(HashSet()) { index.getEntry(it) != null }
		return (files.written + files.untracked)
			.flatMap { path ->
				val isReplaced = (path in files.untracked || index.getEntry(path) == null) && isThere(fileAt(path).toPath())
				inTheWayOf(path, removable).ifEmpty { if (isReplaced && removable.none { it.startsWith("$path/") }) listOf(path) else emptyList() }
			}.distinct()
	}

	/** JGit leaves out a file that takes the place of a directory. */
	private fun writeMissing(
		hash: String,
		files: StashedFiles,
	) {
		val missing = files.written.filterNot { isThere(fileAt(it).toPath()) }
		if (missing.isEmpty()) return
		val commit = resolveCommit(hash).name
		// Another version of them can be staged
		withCopyOfIndex { copy ->
			copy
				.checkout()
				.setStartPoint(commit)
				.addPaths(missing)
				.call()
		}
		check(missing.all { isThere(fileAt(it).toPath()) }) { "Not restored: ${missing.joinToString()}" }
	}

	/** Restores the files, and also what was staged of them if [withIndex]. */
	private fun restore(
		hash: String,
		withIndex: Boolean,
	): Boolean {
		val staged = stagedPaths()
		val unresolved = conflictingPaths()
		return try {
			git
				.stashApply()
				.setStashRef(hash)
				.setRestoreIndex(withIndex)
				.call()
			writeMissing(hash, filesOf(hash))
			// JGit leaves the restored changes staged, and a merge is refused while anything is
			if (!withIndex) unstage(stagedPaths() - staged)
			true
		} catch (_: StashApplyFailureException) {
			restoreBinaryConflicts(before = unresolved)
			false
		}
	}

	/** Deletes the stash [hash], or the oldest of them if it is in the list more than once. */
	suspend fun drop(hash: String) = io { dropUnlessReserved(hash) }

	/** Deletes exactly [stash], and fails if it is not in the list any more. */
	suspend fun drop(stash: GitStash) = io { dropUnlessReserved(stash.hash, stash) }

	private fun dropUnlessReserved(
		hash: String,
		chosen: GitStash? = null,
	) {
		synchronized(locks.stashes) {
			if (hash == reserved()) throw GitException.OperationUnfinished()
			dropNow(hash, chosen)
		}
	}

	/** The stash that an operation will still restore, if one is not over. */
	private fun reserved(isLocked: Boolean = operations.isLocked): String? =
		pending?.takeIf { isLocked || operationState() != GitOperationState.NONE }

	/**
	 * The changes that were stashed for an operation which ended without restoring them, as when the app was
	 * closed, or when they conflicted. If there are more, these are the last ones.
	 */
	suspend fun unrestored(): GitStash? {
		val hashes =
			io {
				synchronized(locks.stashes) {
					findUnknown()
					val reserved = reserved()
					operationStashes.map { it.hash }.filter { it != reserved }
				}
			}
		if (hashes.isEmpty()) return null
		val stashes = list().associateBy { it.hash }
		return hashes.asReversed().firstNotNullOfOrNull { stashes[it] }
	}

	/** Makes the [unrestored] stash [hash] one like the others, once the user knows of it. */
	suspend fun forgetUnrestored(hash: String) {
		io { synchronized(locks.stashes) { if (hash != reserved()) forget(hash) } }
	}

	/** JGit only takes the number of a stash, and that changes with every other one that is made or dropped. */
	private fun dropNow(
		hash: String,
		chosen: GitStash? = null,
	) {
		git.stashDrop().setStashRef(indexOf(hash, chosen)).call()
		if (git.stashList().call().none { it.name == hash }) forget(hash)
	}

	private fun indexOf(
		hash: String,
		chosen: GitStash?,
	): Int = listNow().lastOrNull { if (chosen == null) it.hash == hash else it.key == chosen.key }?.index ?: throw GitException.UnknownRevision(hash)

	/** Deletes all stashes, but not one that an operation will still restore. */
	suspend fun clear() {
		io {
			synchronized(locks.stashes) {
				val reserved = reserved()
				if (reserved == null) {
					git.stashDrop().setAll(true).call()
					operationStashes = emptyList()
				} else {
					git.stashList().call().map { it.name }.filter { it != reserved }.forEach { dropNow(it) }
				}
			}
		}
	}

	/** The files that a stash changes, against the commit that it was made on. */
	suspend fun changes(stash: GitStash): List<FileChange> =
		history.changes(history.parentOf(stash.hash), GitVersion.Stash(stash.hash))

	/**
	 * Runs [block] with the local changes stashed, if there are any, and restores them if it finished. They
	 * stay in the stash if it stopped with conflicts, and if they conflict with what it did.
	 *
	 * Refused while another operation is not finished. JGit would forget that operation when it stashes, and the
	 * changes that are stashed for it would not be restored.
	 */
	internal suspend fun around(block: suspend () -> GitResult): GitResult = alone { stashAround(block) }

	private suspend fun stashAround(block: suspend () -> GitResult): GitResult {
		if (operationState() != GitOperationState.NONE) throw GitException.OperationUnfinished()
		val hasChanges = hasLocalChanges()
		// If the app is closed before the stash is restored, it is known what it is for
		val stashed =
			synchronized(locks.stashes) {
				// One that is left is from an operation that ended elsewhere, as in the terminal
				leavePending()
				// Nothing is stashed if only a submodule has another commit checked out
				if (!hasChanges) return@synchronized null
				val before = operationStashes
				val last = git.stashList().call().firstOrNull()?.name
				operationStashes = before + OperationStash(UNKNOWN + last.orEmpty(), isLeft = true)
				var hash: String? = null
				try {
					hash = stash(OPERATION_MESSAGE, includeUntracked = false)
				} finally {
					operationStashes = before + listOfNotNull(hash?.let { OperationStash(it, isLeft = false) })
				}
				hash
			} ?: return block()

		val result =
			try {
				block()
			} catch (e: Throwable) {
				if (!repository.repositoryState.canCheckout()) throw e
				if (!restoreAndDrop(stashed) && e !is CancellationException) throw GitException.StashLeft(stashed, OPERATION_MESSAGE, e)
				throw e
			}
		return when (result) {
			GitResult.Done, GitResult.UpToDate, is GitResult.Failed, is GitResult.LocalChanges -> restorePending(result, stashed)
			else -> result
		}
	}

	/** Restores what [around] stashed, once the operation that stopped is over with [result]. */
	internal fun restorePending(result: GitResult): GitResult {
		val stashed = synchronized(locks.stashes) { pending } ?: return result
		return if (result == GitResult.Done || result == GitResult.UpToDate) restorePending(result, stashed) else result
	}

	private fun restorePending(
		result: GitResult,
		stashed: String,
	): GitResult = if (restoreAndDrop(stashed)) result else GitResult.StashNotRestored(stashed, OPERATION_MESSAGE, result)

	/** Returns false if the stash is left, which [unrestored] tells of from then on. */
	private fun restoreAndDrop(hash: String): Boolean =
		synchronized(locks.stashes) {
			leavePending()
			if (git.stashList().call().none { it.name == hash } || inTheWayOf(filesOf(hash)).isNotEmpty()) return false
			try {
				// JGit fails with another error if it cannot lock it, after it changed some of the files
				repository.lockDirCache().unlock()
				if (!canStageAgain(hash) || !restore(hash, withIndex = true)) return false
			} catch (_: IOException) {
				return false
			} catch (_: JGitInternalException) {
				// What the operation did is not undone by that
				return false
			}
			dropNow(hash)
			true
		}
}
