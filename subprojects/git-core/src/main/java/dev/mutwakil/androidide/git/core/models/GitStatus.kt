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
    val conflicted: List<FileChange>
) {
    /** The changes of tracked files. */
    val changes: List<FileChange>
        get() = staged + unstaged

    /** Whether a merge has conflicts that are not resolved. */
    val isMerging: Boolean
        get() = state == GitOperationState.MERGING && hasConflicts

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
