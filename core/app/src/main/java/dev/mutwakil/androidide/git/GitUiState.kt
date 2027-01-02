package dev.mutwakil.androidide.git

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.core.ConflictFile
import dev.mutwakil.androidide.git.core.GitCredentials
import dev.mutwakil.androidide.git.core.GitWorkTree.ConflictSide
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.FileDiff
import dev.mutwakil.androidide.git.core.models.GitBranch
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitHead
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitRemote
import dev.mutwakil.androidide.git.core.models.GitStash
import dev.mutwakil.androidide.git.core.models.GitStatus
import dev.mutwakil.androidide.git.core.models.GitTag
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogEntry
import dev.mutwakil.androidide.git.core.models.LogQuery
import dev.mutwakil.androidide.git.core.models.PushRequest
import dev.mutwakil.androidide.git.core.models.RebaseStep
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId

/** What the git tool window knows of the repository of the open project. */
data class GitUiState(
	val availability: Availability = Availability.LOADING,
	val status: GitStatus = GitStatus.EMPTY,
	/** The checked out branch, or null if there is none. */
	val branch: GitBranch? = null,
	/** The whole hash of the last commit, or null before the first one. */
	val head: String? = null,
	val branches: List<GitBranch> = emptyList(),
	val recentBranches: List<String> = emptyList(),
	val tags: List<GitTag> = emptyList(),
	val remotes: List<GitRemote> = emptyList(),
	val stashes: List<GitStash> = emptyList(),
	/** The one of [stashes] whose files are shown, and that is dropped or popped. See [GitStash.key]. */
	val openStash: GitStash? = null,
	/** Why the state could not be read the last time, or null if it was. */
	val error: String? = null,
) {
	enum class Availability {
		LOADING,
		NO_REPOSITORY,

		/** There is one, but it cannot be opened. [error] tells why. */
		FAILED,
		READY,
	}

	/** What was checked out when this was read, for what must not be done to anything else. */
	val shown: GitHead
		get() = GitHead(branch?.fullName, head)

	/**
	 * The side of a conflict that has the changes of the user. To git they are "theirs" if a rebase puts them on top of
	 * the other branch, and if they come out of a stash, which is what conflicts without an operation are from.
	 */
	val yours: ConflictSide
		get() =
			when (status.state) {
				GitOperationState.REBASING -> ConflictSide.THEIRS
				GitOperationState.NONE -> if (status.isOfSquash) ConflictSide.OURS else ConflictSide.THEIRS
				else -> ConflictSide.OURS
			}

	/** The paths that the next commit has in any case. Git commits what is staged of a merge, a pick or a revert only whole. */
	val required: Set<String>
		get() = if (status.state == GitOperationState.NONE) emptySet() else status.staged.mapTo(HashSet()) { it.path }

	/** The dialog for a branch that starts at the commit that is shown, also if another one is checked out meanwhile. */
	val newBranch: GitDialog.NewBranch
		get() = GitDialog.NewBranch(head, headLabel)

	/** As [newBranch], or null before the first commit. */
	val newTag: GitDialog.NewTag?
		get() = head?.let { GitDialog.NewTag(it, headLabel) }

	/** What the current branch can be merged or rebased with. A tag has its full name if the short one can be that of another ref. */
	val otherRefs: List<String>
		get() {
			val names = branches.mapTo(HashSet()) { it.name }

			fun isAmbiguous(name: String) = name in names || ObjectId.isId(name) || OTHER_REF.matches(name)
			return branches.filterNot { it.isCurrent }.map(::revisionOf) + tags.map { if (isAmbiguous(it.name)) Constants.R_TAGS + it.name else it.name }
		}

	/** The short name if only [branch] has it, and else the full one. */
	fun revisionOf(branch: GitBranch): String =
		if (branch.isRemote && branches.count { it.name == branch.name } == 1 && !branch.name.startsWith(Constants.R_REFS)) branch.name else branch.revision

	/** The name of the branch, or the commit that is checked out without one. */
	val headLabel: String
		get() = branch?.name ?: head.orEmpty().take(8)

	private companion object {
		/** What git looks for before tags: refs as `HEAD` and `FETCH_HEAD`, and names as `heads/main`. */
		val OTHER_REF = Regex("[A-Z_]+|(refs|heads|tags|remotes)/.*")
	}
}

data class LogUiState(
	val query: LogQuery = LogQuery(),
	val entries: List<LogEntry> = emptyList(),
	val isLoading: Boolean = false,
	val isAtEnd: Boolean = false,
	val error: String? = null,
	/** The hashes of the selected commits, in the order in which they were selected. */
	val selection: List<String> = emptyList(),
	val details: CommitDetails? = null,
) {
	val selected: List<LogEntry>
		get() = entries.filter { it.commit.hash in selection }
}

data class CommitDetails(
	val commit: GitCommit,
	val parent: GitVersion,
	val changes: List<FileChange>,
)

data class CommitDraft(
	val message: String = "",
	/** The paths of the files to commit. */
	val checked: Set<String> = emptySet(),
	val amend: Boolean = false,
	val signOff: Boolean = false,
)

/** Files to compare in two versions. */
data class DiffRequest(
	val title: String,
	val changes: List<FileChange>,
	val index: Int,
	val from: GitVersion,
	val to: GitVersion,
)

/** What a push would send, as it was shown to the user. */
data class PushPreview(
	val remote: String,
	val remoteBranch: String,
	/** The newest ones. There can be more, see [count] and [GitViewModel.olderToPush]. */
	val commits: List<GitCommit>,
	/** The last commit to push. */
	val tip: String,
	/** What the remote branch had when it was fetched last, or null if it is new. */
	val remoteTip: String?,
	/** How many commits are pushed. */
	val count: Int = commits.size,
) {
	/** A push of exactly this. */
	fun request(
		branch: String,
		forceWithLease: Boolean,
		tags: Boolean,
	) = PushRequest(remote, branch, remoteBranch, forceWithLease, tags, upTo = tip, lease = remoteTip ?: PushRequest.NO_COMMIT)
}

/** What a diff shows, and how. */
data class DiffState(
	/** Of the change in [DiffRequest.changes]. */
	val index: Int,
	val sideBySide: Boolean = false,
	val wholeFile: Boolean = false,
	val ignoreWhitespace: Boolean = false,
	/** Null while it is read. */
	val diff: Result<FileDiff>? = null,
)

/** A file with conflicts, and what the user chose for them. */
data class MergeState(
	/** Null while it is read. It is null inside if the file has no text. */
	val file: Result<ConflictFile?>? = null,
	/** What the file had when it was read. */
	val text: String? = null,
	/** The sides to keep of each conflict, by its number. */
	val choices: Map<Int, List<ConflictSide>> = emptyMap(),
) {
	val conflicts: List<ConflictFile.Conflict>
		get() = file?.getOrNull()?.conflicts.orEmpty()

	val isResolved: Boolean
		get() = conflicts.isNotEmpty() && choices.size == conflicts.size

	/** The text of the file with the choices. */
	fun resolve(): String {
		val lines = conflicts.mapIndexed { i, conflict -> choices.getValue(i).flatMap { if (it == ConflictSide.OURS) conflict.ours else conflict.theirs } }
		return file!!.getOrThrow()!!.resolve(lines)
	}
}

/** The dialogs of the tool window. They are kept here, so that they outlive the views. */
sealed interface GitDialog {
	data class NewBranch(
		val startPoint: String?,
		val label: String,
	) : GitDialog

	data class NewTag(
		val revision: String,
		val label: String,
	) : GitDialog

	data class RenameBranch(
		val name: String,
	) : GitDialog

	data object CheckoutRevision : GitDialog

	data class Merge(
		val source: String?,
	) : GitDialog

	data class Rebase(
		val onto: String?,
	) : GitDialog

	data object Pull : GitDialog

	data class Push(
		val branch: String,
		val upTo: GitCommit? = null,
		/** Where to push to, or null for where the branch is pushed to usually. */
		val remote: String? = null,
		val remoteBranch: String? = null,
	) : GitDialog

	/** Moves [branch], or HEAD without one, from [head] to [commit]. They are those of the state that was shown. */
	data class Reset(
		val commit: GitCommit,
		val branch: GitBranch?,
		val head: String?,
	) : GitDialog

	data object Remotes : GitDialog

	data class Credentials(
		val rejected: Boolean,
		/** Who asks for them. They go to nobody else. */
		val server: String,
		val retry: (GitCredentials) -> Unit,
	) : GitDialog

	data class Identity(
		val retry: () -> Unit,
	) : GitDialog

	data object Stash : GitDialog

	data class Confirm(
		val title: UiText,
		val message: UiText,
		val confirm: UiText,
		val action: () -> Unit,
		/** What the user chose by closing it, if that is anything. */
		val decline: (() -> Unit)? = null,
	) : GitDialog

	data class Failure(
		val title: UiText,
		val message: UiText,
	) : GitDialog

	/** An operation was refused, as it would overwrite changes that are not committed. */
	data class LocalChanges(
		val paths: List<String>,
		val smart: (() -> Unit)?,
		val force: (() -> Unit)?,
	) : GitDialog

	/** A push was refused, as the remote has commits that are not here. */
	data class RemoteHasMore(
		val request: PushRequest,
	) : GitDialog

	data object Conflicts : GitDialog

	data class MergeEditor(
		val path: String,
	) : GitDialog {
		val state = MutableStateFlow(MergeState())
	}

	data class Diff(
		val request: DiffRequest,
	) : GitDialog {
		val state = MutableStateFlow(DiffState(request.index.coerceIn(request.changes.indices)))

		/** What reads the diff. Each dialog has its own, as another one can be opened over this one. */
		internal var loading: Job? = null
	}

	data class FileHistory(
		val path: String,
	) : GitDialog

	data class Blame(
		val path: String,
	) : GitDialog

	data class RebaseEditor(
		val steps: List<RebaseStep>,
		/** The branch that the steps are of. */
		val target: String,
	) : GitDialog {
		val plan = MutableStateFlow(RebasePlan(steps))

		/** The index of the step whose message is being edited. */
		val editing = MutableStateFlow<Int?>(null)
	}

	data class Reword(
		val commit: GitCommit,
		/** What the user saw checked out when it was opened. */
		val shown: GitHead,
	) : GitDialog

	data class Squash(
		/** The oldest first. */
		val commits: List<GitCommit>,
		val shown: GitHead,
	) : GitDialog

	data class Compare(
		val title: UiText,
		val from: GitVersion,
		val to: GitVersion,
	) : GitDialog

	class ApplyPatch : GitDialog {
		/** Here and not in the state that Android saves, as a patch can be larger than that may be. */
		var text by mutableStateOf("")
	}
}

/** Something to tell the user once. */
sealed interface GitEvent {
	data class Message(
		val text: UiText,
	) : GitEvent

	class SharePatch(
		val name: String,
		val patch: ByteArray,
	) : GitEvent
}

/** The tabs of the git window. */
enum class GitTab(
	@param:StringRes val title: Int,
) {
	COMMIT(R.string.commit),
	LOG(R.string.git_log),
	STASH(R.string.git_stash),
	CONSOLE(R.string.git_console),
}
