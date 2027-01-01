package dev.mutwakil.androidide.git.core.models

import org.eclipse.jgit.lib.ObjectId
import dev.mutwakil.androidide.git.core.graph.GraphRow

data class GitAuthor(
	val name: String,
	val email: String,
)

/** What git is in the middle of, until the user continues or aborts it. */
enum class GitOperationState { NONE, MERGING, REBASING, CHERRY_PICKING, REVERTING }

/** How an operation that can stop halfway ended. */
sealed interface GitResult {
	data object Done : GitResult

	data object UpToDate : GitResult

	/** Stopped with conflicts in [paths], in the state that [GitOperationState] tells. */
	data class Conflicts(
		val paths: List<String>,
	) : GitResult

	/** An interactive rebase stopped at a commit to edit it. */
	data object StoppedForEdit : GitResult

	/** Refused, as it would overwrite the local changes in [paths]. */
	data class LocalChanges(
		val paths: List<String>,
	) : GitResult

	/**
	 * The operation ended with [outcome], but the changes that were stashed for it conflict with the files now.
	 * They are still in the stash with the [hash] and the [message].
	 */
	data class StashNotRestored(
		val hash: String,
		val message: String,
		val outcome: GitResult,
	) : GitResult

	data class Failed(
		val reason: String,
	) : GitResult
}

enum class GitRefKind { HEAD, LOCAL_BRANCH, REMOTE_BRANCH, TAG }

data class GitRef(
	val name: String,
	val kind: GitRefKind,
)

data class GitTag(
	val name: String,
	val target: String,
	val message: String?,
)

data class GitRemote(
	val name: String,
	val fetchUrl: String,
	val pushUrl: String,
)

/** What is checked out. */
data class GitHead(
	/** The full name of the branch, or null if only a commit is checked out. */
	val branch: String?,
	/** The whole hash of the last commit, or null if the branch has none yet. */
	val commit: String?,
)

data class GitStash(
	val index: Int,
	val hash: String,
	val message: String,
	val timestamp: Long,
	/** When it was put into the list, which is later than [timestamp] for one that was stored again. */
	val storedAt: Long = timestamp,
	/** Which of those with the same [hash] and [storedAt] it is, counted from the oldest. */
	val occurrence: Int = 1,
	/** How many of those there were. If that is not so any more, [occurrence] can mean another one. */
	val copies: Int = 1,
) {
	/**
	 * Tells it from the others of a list, also from those with the same [hash], and finds it in a later list. Git
	 * only knows a stash by its place, and keeps the time that it was stored at when others are deleted. Of those
	 * that were stored within the same second, none is found once one of them was deleted or added.
	 */
	val key: String
		get() = "$hash@$storedAt#$occurrence/$copies"
}

/** Which commits a log shows. The empty values do not restrict it. */
data class LogQuery(
	/** A part of the message, or the start of the hash. */
	val text: String = "",
	val refs: List<String> = emptyList(),
	val author: String = "",
	val since: Long? = null,
	val path: String = "",
) {
	/** Whether commits between two that are shown can be missing, so that no graph can connect them. */
	val isFiltered: Boolean
		get() = text.isNotBlank() || author.isNotBlank() || since != null || path.isNotBlank()
}

data class LogEntry(
	val commit: GitCommit,
	val refs: List<GitRef>,
	val graph: GraphRow?,
)

/** A version of the files of a repository. */
sealed interface GitVersion {
	data class Commit(
		val hash: String,
	) : GitVersion

	/** A stash, with the files in it that were not tracked. */
	data class Stash(
		val hash: String,
	) : GitVersion

	/** The files on disk. */
	data object WorkTree : GitVersion

	/** No files at all, as before the first commit. */
	data object Empty : GitVersion
}

data class BlameLine(
	val number: Int,
	val text: String,
	/** The commit that the line is from, or null if it is not committed. */
	val hash: String?,
	val author: String,
	val timestamp: Long,
	val summary: String,
)

data class FileRevision(
	val commit: GitCommit,
	/** The path of the file in the commit, which differs from the current one if it was renamed since. */
	val path: String,
)

data class CommitRequest(
	val message: String,
	val paths: Collection<String>,
	val amend: Boolean = false,
	val signOff: Boolean = false,
	val author: GitAuthor? = null,
	/** Commits without a signature even if the git config asks for one. */
	val allowUnsigned: Boolean = false,
	/**
	 * If it is given, nothing is committed unless this branch is still checked out. Its last commit must be the same
	 * too if that is amended, or if there is no branch.
	 */
	val expected: GitHead? = null,
)

data class MergeOptions(
	val fastForward: FastForward = FastForward.ALLOWED,
	val squash: Boolean = false,
	val commit: Boolean = true,
	val message: String? = null,
) {
	enum class FastForward { ALLOWED, ONLY, NEVER }
}

enum class ResetMode { SOFT, MIXED, HARD }

/** What happens to local changes that are in the way of a checkout. */
enum class CheckoutMode {
	/** The checkout is refused. */
	SAFE,

	/** They are stashed, and restored after it. */
	SMART,

	/** They are lost. */
	FORCE,
}

enum class RebaseAction { PICK, REWORD, EDIT, SQUASH, FIXUP, DROP }

data class RebaseStep(
	val commit: GitCommit,
	val action: RebaseAction = RebaseAction.PICK,
	/** The message to use with [RebaseAction.REWORD] and [RebaseAction.SQUASH], or null for the default. */
	val message: String? = null,
)

data class PushRequest(
	val remote: String,
	val branch: String,
	val remoteBranch: String = branch,
	val forceWithLease: Boolean = false,
	val tags: Boolean = false,
	/** A commit of [branch] to push up to, or null for all of it. */
	val upTo: String? = null,
	/**
	 * The commit that the remote branch may have, for [forceWithLease]. Null for the one that was fetched last, and
	 * [NO_COMMIT] if it must not exist.
	 */
	val lease: String? = null,
) {
	companion object {
		val NO_COMMIT: String = ObjectId.zeroId().name
	}
}

data class PullRequest(
	val remote: String,
	val remoteBranch: String,
	val rebase: Boolean = false,
	val fastForward: MergeOptions.FastForward = MergeOptions.FastForward.ALLOWED,
)

data class GitProgress(
	val task: String,
	/** From 0 to 1, or null while the amount of work is not known. */
	val fraction: Float?,
)
