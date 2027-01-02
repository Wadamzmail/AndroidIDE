package dev.mutwakil.androidide.git.core

import java.io.File

/** What a git operation cannot do for a reason that the user can act on. */
sealed class GitException(
	message: String,
	cause: Throwable? = null,
) : Exception(message, cause) {
	class UnknownRevision(
		val revision: String,
	) : GitException("Unknown revision: $revision")

	class CannotDelete(
		val file: File,
	) : GitException("Cannot delete $file")

	/** Another git process works in the repository, or one ended without deleting its lock. */
	class Locked(
		val file: File,
		cause: Throwable,
	) : GitException("Cannot lock $file", cause)

	class NothingToCommit : GitException("Nothing to commit")

	class UnresolvedConflicts(
		val paths: List<String>,
	) : GitException("Unresolved conflicts: ${paths.joinToString()}")

	/** Files on disk that git does not have would be lost, as another file has to be in their place. */
	class FilesInTheWay(
		val paths: List<String>,
	) : GitException("In the way: ${paths.joinToString()}")

	/** Only the commit of a submodule is in this repository, and not its files. */
	class IsSubmodule(
		val path: String,
	) : GitException("$path is a submodule")

	/** A merge, rebase, cherry-pick or revert has to be finished or aborted first. */
	class OperationUnfinished : GitException("Another operation is not finished")

	/** Finishing an operation commits all that is staged, and [paths] were not among the files to commit. */
	class MoreIsStaged(
		val paths: List<String>,
	) : GitException("Also staged: ${paths.joinToString()}")

	/** The git config wants commits or tags to be signed, and nothing here can sign. */
	class SignatureWanted : GitException("The git config asks for signatures")

	/** An operation failed, and the changes that were stashed for it are still in the stash [hash], with the message [stash]. */
	class StashLeft(
		val hash: String,
		val stash: String,
		cause: Throwable,
	) : GitException("The local changes are still in the stash $hash", cause)

	/** An operation failed, and not all that it had changed could be put back. What was there before is in [backup]. */
	class NotRestored(
		val backup: File,
		cause: Throwable,
	) : GitException("Not everything could be restored. It is in $backup", cause)

	/** The history cannot be edited from a commit without a parent, or over a merge commit. */
	class CannotEditHistory(
		val hash: String,
	) : GitException("Cannot edit the history from $hash")

	/** A merge has no single parent whose state could come back, and the first commit has none. */
	class CannotRevert(
		val hash: String,
	) : GitException("Cannot revert $hash")

	/** The branch got or lost commits after the steps of a rebase were read, and it would lose them now. */
	class HistoryMoved : GitException("The branch has changed")

	/** A rebase has stopped at another commit than the one that was to be left out, or has ended. */
	class RebaseMoved : GitException("The rebase is at another commit")

	/** The file has other contents than those that its new text was made from. */
	class FileChanged(
		val path: String,
	) : GitException("$path has changed")

	class NoRemote : GitException("The repository has no remote")

	/** The app cannot connect over SSH. */
	class SshNotSupported(
		val url: String,
	) : GitException("SSH is not supported: $url")

	/** Another branch or commit is checked out than the one that the operation was for. */
	class HeadChanged : GitException("Another branch or commit is checked out")

	class DetachedHead : GitException("No branch is checked out")

	/** The remote wants a user name and a token, or refused those that it got. */
	class AuthenticationRequired(
		val rejected: Boolean,
		/** Who asks, as `https://example.com`. */
		val server: String,
	) : GitException("Authentication required")

	/** A remote on another host than the one that the user name and the token are for wants to have some. */
	class OtherHost(
		val remote: String,
	) : GitException("$remote asks for a sign-in")

	/** The server at [url] wants a sign-in, and others could read that on the way to it. */
	class NotEncrypted(
		val url: String,
	) : GitException("No sign-in without encryption: $url")

	class FileTooLarge(
		val path: String,
	) : GitException("$path is too large")
}
