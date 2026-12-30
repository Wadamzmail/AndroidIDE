package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitStash
import dev.mutwakil.androidide.git.core.models.GitVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.eclipse.jgit.api.errors.StashApplyFailureException
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap

/** Changes that are put aside. */
class GitStashes internal constructor(
	repository: Repository,
	private val history: GitHistory,
) : GitComponent(repository) {
	private companion object {
		const val OPERATION_MESSAGE = "Uncommitted changes before an operation"
		const val PENDING_FILE = "ANDROIDIDE_AUTOSTASH"

		/** By the directory of the repository, as it can be open more than once. */
		val LOCKS = ConcurrentHashMap<File, Locks>()
	}

	/** The hash of the stash that an operation will restore when it is over. The app can be closed meanwhile. */
	private var pending: String?
		get() = pendingFile.takeIf { it.exists() }?.readText()?.trim()
		set(value) = if (value == null) pendingFile.delete().let {} else pendingFile.writeText(value)

	private val pendingFile: File
		get() = File(repository.directory, PENDING_FILE)

	private class Locks {
		/** Held from finding a stash to dropping it, as another one in between would change the numbers. */
		val stashes = Any()

		/** Held during operations that check something out, until the changes stashed for them are restored. */
		val operations = Mutex()
	}

	private val locks = LOCKS.getOrPut(repository.directory.canonicalFile) { Locks() }

	/** Runs [block] while no other operation checks something out, or has changes stashed that it will restore. */
	internal suspend fun <T> alone(block: suspend () -> T): T = locks.operations.withLock { block() }

	suspend fun list(): List<GitStash> =
		io {
			git.stashList().call().mapIndexed { index, commit ->
				GitStash(index, commit.name, commit.shortMessage, commit.committerIdent.`when`.time)
			}
		}

	/** Puts the local changes aside. Returns false if there are none. */
	suspend fun create(
		message: String? = null,
		includeUntracked: Boolean = false,
	): Boolean = io { stash(message, includeUntracked) != null }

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
	 * conflicts, or is [GitResult.LocalChanges] if nothing was restored.
	 */
	suspend fun apply(
		hash: String,
		drop: Boolean = false,
	): GitResult =
		io {
			synchronized(locks.stashes) {
				val inTheWay = untrackedIn(hash).filter { Files.exists(fileAt(it).toPath(), LinkOption.NOFOLLOW_LINKS) }
				if (inTheWay.isNotEmpty()) return@io GitResult.LocalChanges(inTheWay)
				if (!restore(hash, withIndex = false)) {
					val conflicts = conflictingPaths()
					return@io if (conflicts.isEmpty()) GitResult.LocalChanges(emptyList()) else GitResult.Conflicts(conflicts)
				}
				if (drop) dropNow(hash)
			}
			GitResult.Done
		}

	/** The files of a stash that were not tracked. JGit only finds that it cannot restore them after it restored the others. */
	private fun untrackedIn(hash: String): List<String> =
		RevWalk(repository).use { walk ->
			val stash = walk.parseCommit(resolveCommit(hash))
			if (stash.parentCount < 3) return emptyList()
			TreeWalk(repository).use { files ->
				files.isRecursive = true
				files.addTree(walk.parseCommit(stash.getParent(2)).tree)
				generateSequence { if (files.next()) files.pathString else null }.toList()
			}
		}

	/** Restores the files, and also what was staged of them if [withIndex]. */
	private fun restore(
		hash: String,
		withIndex: Boolean,
	): Boolean {
		val staged = stagedPaths()
		return try {
			git
				.stashApply()
				.setStashRef(hash)
				.setRestoreIndex(withIndex)
				.call()
			// JGit leaves the restored changes staged, and a merge is refused while anything is
			if (!withIndex) unstage(stagedPaths() - staged)
			true
		} catch (_: StashApplyFailureException) {
			restoreBinaryConflicts()
			false
		}
	}

	suspend fun drop(hash: String) {
		io {
			if (hash == reserved()) throw GitException.OperationUnfinished()
			synchronized(locks.stashes) { dropNow(hash) }
		}
	}

	/** The stash that an operation will still restore, if one is not over. */
	private fun reserved(): String? = pending?.takeIf { locks.operations.isLocked || operationState() != GitOperationState.NONE }

	/** The changes that were stashed for an operation which ended without restoring them, as when the app was closed. */
	suspend fun unrestored(): GitStash? {
		val hash = io { if (reserved() == null) pending else null } ?: return null
		return list().firstOrNull { it.hash == hash }
	}

	/** Makes the [unrestored] stash one like the others, once the user knows of it. */
	suspend fun forgetUnrestored() {
		io { if (reserved() == null) pending = null }
	}

	/** JGit only takes the number of a stash, and that changes with every other one that is made or dropped. */
	private fun dropNow(hash: String) {
		val index = git.stashList().call().indexOfFirst { it.name == hash }
		if (index == -1) throw GitException.UnknownRevision(hash)
		git.stashDrop().setStashRef(index).call()
	}

	/** Deletes all stashes, but not one that an operation will still restore. */
	suspend fun clear() {
		io {
			val reserved = reserved()
			synchronized(locks.stashes) {
				if (reserved == null) {
					git.stashDrop().setAll(true).call()
				} else {
					git.stashList().call().map { it.name }.filter { it != reserved }.forEach(::dropNow)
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
		// One that is left is from an operation that ended elsewhere, as in the terminal. It stays in the stash.
		pending = null
		// Nothing is stashed if only a submodule has another commit checked out
		val stashed = (if (hasChanges) stash(OPERATION_MESSAGE, includeUntracked = false) else null) ?: return block()
		// If the app is closed before it is restored, it is known what the stash is for
		pending = stashed

		val result =
			try {
				block()
			} catch (e: Throwable) {
				if (!repository.repositoryState.canCheckout()) throw e
				if (restoreAndDrop(stashed)) {
					pending = null
				} else if (e !is CancellationException) {
					throw GitException.StashLeft(stashed, OPERATION_MESSAGE, e)
				}
				throw e
			}
		return when (result) {
			GitResult.Done, GitResult.UpToDate, is GitResult.Failed, is GitResult.LocalChanges -> restorePending(result, stashed)
			else -> result
		}
	}

	/** Restores what [around] stashed, once the operation that stopped is over with [result]. */
	internal fun restorePending(result: GitResult): GitResult {
		val stashed = pending ?: return result
		return if (result == GitResult.Done || result == GitResult.UpToDate) restorePending(result, stashed) else result
	}

	private fun restorePending(
		result: GitResult,
		stashed: String,
	): GitResult {
		pending = null
		return if (restoreAndDrop(stashed)) result else GitResult.StashNotRestored(stashed, OPERATION_MESSAGE, result)
	}

	private fun restoreAndDrop(hash: String): Boolean =
		synchronized(locks.stashes) {
			if (git.stashList().call().none { it.name == hash } || !restore(hash, withIndex = true)) return false
			dropNow(hash)
			true
		}
}
