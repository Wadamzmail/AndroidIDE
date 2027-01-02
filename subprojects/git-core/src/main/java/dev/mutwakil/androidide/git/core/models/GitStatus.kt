package dev.mutwakil.androidide.git.core.models

/**
 * Represents the aggregate status of a Git repository.
 */
data class GitStatus(
    val isClean: Boolean,
    val hasConflicts: Boolean,
    /** What git is in the middle of. */
    val state: GitOperationState,
    val staged: List<FileChange>,
    val unstaged: List<FileChange>,
    val untracked: List<FileChange>,
    val conflicted: List<FileChange>,
    /** Whether the conflicts are of a squashed merge that was begun outside the app, which git has no state for. */
    val isOfSquash: Boolean = false,
    /** Tells one stop of a rebase from another, or null if none goes on. */
    val stop: String? = null,
) {
    /** The changes of tracked files. */
    val changes: List<FileChange>
        get() = staged + unstaged

    companion object {
        val EMPTY = GitStatus(
            isClean = true,
            hasConflicts = false,
            state = GitOperationState.NONE,
            staged = emptyList(),
            unstaged = emptyList(),
            untracked = emptyList(),
            conflicted = emptyList()
        )
    }
}
