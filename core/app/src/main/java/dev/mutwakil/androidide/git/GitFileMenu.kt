package dev.mutwakil.androidide.git

import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange

/** What git can do with the file or the directory at [path], which is empty for the repository itself. */
internal class GitFileMenu(
	private val state: GitUiState,
	val path: String,
	private val isDirectory: Boolean,
	private val hasGitignore: Boolean,
) {
	enum class Action { COMMIT, ADD, RESOLVE, IGNORE, CREATE_GITIGNORE, DIFF, HISTORY, ANNOTATE, ROLLBACK }

	private val status = state.status

	private fun List<FileChange>.here() = filter { path.isEmpty() || it.path == path || it.path.startsWith("$path/") }

	val untracked = status.untracked.here()
	val conflicted = status.conflicted.here()

	/** Of files that git knows. One that is staged and changed again is in both lists. */
	val changed = status.changes.here().distinctBy { it.path }

	private val isTracked = !isDirectory && state.head != null && untracked.isEmpty() && status.staged.none { it.path == path && it.type == ChangeType.ADDED }

	val actions: List<Action> =
		buildList {
			if (conflicted.isNotEmpty()) add(Action.RESOLVE)
			if (changed.isNotEmpty() || untracked.isNotEmpty()) add(Action.COMMIT)
			if (untracked.isNotEmpty()) {
				add(Action.ADD)
				// The whole repository cannot be ignored
				if (path.isNotEmpty()) add(Action.IGNORE)
			}
			if (isDirectory && !hasGitignore) add(Action.CREATE_GITIGNORE)
			if (changed.isNotEmpty() || untracked.isNotEmpty()) add(Action.DIFF)
			if (isTracked) {
				add(Action.HISTORY)
				add(Action.ANNOTATE)
			}
			if (changed.isNotEmpty()) add(Action.ROLLBACK)
		}
}
