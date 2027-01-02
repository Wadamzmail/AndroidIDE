package dev.mutwakil.androidide.actions.filetree

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.ActionMenu
import dev.mutwakil.androidide.actions.markInvisible
import dev.mutwakil.androidide.actions.requireFile
import dev.mutwakil.androidide.adapters.EditorBottomSheetTabAdapter
import dev.mutwakil.androidide.filetree.FileTreeNode
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitFileMenu
import dev.mutwakil.androidide.git.GitTab
import dev.mutwakil.androidide.git.GitUiState.Availability
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.flashError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.androidx.viewmodel.ext.android.getViewModel
import java.io.File
import java.io.IOException

/** What the Git menu of Android Studio has for a file or a directory. */
class GitFileAction(
	context: Context,
	override val order: Int,
) : ActionMenu {
	override val id = "ide.editor.fileTree.git"
	override var label = "Git"
	override var visible = true
	override var enabled = true
	override var icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_git)
	override var requiresUIThread = true
	override var location = ActionItem.Location.EDITOR_FILE_TREE

	override val children: MutableSet<ActionItem> =
		linkedSetOf<ActionItem>(InitAction(context)).apply {
			GitFileMenu.Action.entries.mapTo(this) { Action(context, it) }
		}

	private abstract class Child(
		context: Context,
		@StringRes label: Int,
		id: String,
	) : BaseFileTreeAction(context, label) {
		override val id = "ide.editor.fileTree.git.$id"

		protected fun ActionData.git(): GitViewModel = requireActivity().getViewModel()

		/** The dialogs of git are shown in its window, and it is what saves and reloads the editors. */
		protected fun ActionData.showGit() = requireActivity().showBottomPanel(EditorBottomSheetTabAdapter.TAB_GIT)
	}

	private class InitAction(
		context: Context,
	) : Child(context, R.string.initialize_git_repository, "init") {
		override fun prepare(data: ActionData) {
			super.prepare(data)
			if (visible && data.git().state.value.availability != Availability.NO_REPOSITORY) markInvisible()
		}

		override suspend fun execAction(data: ActionData) {
			data.showGit()
			data.git().initRepository()
		}
	}

	private class Action(
		context: Context,
		private val action: GitFileMenu.Action,
	) : Child(context, labelOf(action), action.name.lowercase()) {
		private fun menuOf(data: ActionData): GitFileMenu? {
			val git = data.git()
			val file = data.requireFile()
			if (git.state.value.availability != Availability.READY) return null
			// A row can stand for the directories of all source sets
			val files = data[FileTreeNode::class.java]?.takeIf { !it.isWhole }?.covers ?: listOf(file)
			val paths = files.mapNotNull { git.pathOf(it) ?: if (git.isRoot(it)) "" else null }
			if (paths.isEmpty()) return null
			return GitFileMenu(git.state.value, paths, file.isDirectory, File(file, GITIGNORE).exists())
		}

		override fun prepare(data: ActionData) {
			super.prepare(data)
			if (visible && menuOf(data)?.actions?.contains(action) != true) markInvisible()
		}

		override suspend fun execAction(data: ActionData) {
			// The state can have changed since the menu was opened
			val menu = menuOf(data)?.takeIf { action in it.actions } ?: return
			val git = data.git()
			if (action == GitFileMenu.Action.CREATE_GITIGNORE) return createGitignore(data)
			data.showGit()
			when (action) {
				GitFileMenu.Action.COMMIT -> {
					git.checkOnly((menu.changed + menu.untracked).map { it.path })
					git.show(GitTab.COMMIT)
				}

				GitFileMenu.Action.ADD -> {
					git.addToGit(menu.untracked.map { it.path })
				}

				GitFileMenu.Action.RESOLVE -> {
					git.open(GitDialog.Conflicts)
				}

				GitFileMenu.Action.IGNORE -> {
					git.ignore(menu.untracked.map { change -> menu.paths.first { change.path == it || change.path.startsWith("$it/") } }.distinct())
				}

				GitFileMenu.Action.DIFF -> {
					val changes = menu.changed + menu.untracked
					val head = git.state.value.head?.let(GitVersion::Commit) ?: GitVersion.Empty
					git.open(GitDialog.Diff(DiffRequest(changes.first().path, changes, 0, head, GitVersion.WorkTree)))
				}

				GitFileMenu.Action.HISTORY -> {
					git.open(GitDialog.FileHistory(menu.paths.single()))
				}

				GitFileMenu.Action.ANNOTATE -> {
					git.open(GitDialog.Blame(menu.paths.single()))
				}

				GitFileMenu.Action.ROLLBACK -> {
					git.rollback(menu.changed)
				}

				GitFileMenu.Action.CREATE_GITIGNORE -> {
					Unit
				}
			}
		}

		private suspend fun createGitignore(data: ActionData) {
			val activity = data.requireActivity()
			val directory = data.requireFile()
			val file = File(directory, GITIGNORE)
			try {
				withContext(Dispatchers.IO) {
					val text = gitignoreFor(directory, File(IProjectManager.getInstance().projectDirPath)) { activity.assets.open(PROJECT_GITIGNORE).bufferedReader().use { it.readText() } }
					if (!file.createNewFile()) throw IOException("$file is there already")
					file.writeText(text)
				}
			} catch (_: IOException) {
				flashError(R.string.file_tree_paste_failed)
				return
			}
			revealInFileTree(file)
			activity.openFile(file)
			data.git().refresh()
		}
	}

	private companion object {
		const val GITIGNORE = ".gitignore"

		/** That of new projects. */
		const val PROJECT_GITIGNORE = "templates/base/root/gitignore"

		fun labelOf(action: GitFileMenu.Action) =
			when (action) {
				GitFileMenu.Action.COMMIT -> R.string.file_tree_commit
				GitFileMenu.Action.ADD -> R.string.git_add_to_git
				GitFileMenu.Action.RESOLVE -> R.string.git_resolve
				GitFileMenu.Action.IGNORE -> R.string.git_add_to_gitignore
				GitFileMenu.Action.CREATE_GITIGNORE -> R.string.file_tree_create_gitignore
				GitFileMenu.Action.DIFF -> R.string.git_show_diff
				GitFileMenu.Action.HISTORY -> R.string.git_show_history
				GitFileMenu.Action.ANNOTATE -> R.string.git_annotate
				GitFileMenu.Action.ROLLBACK -> R.string.git_rollback_dots
			}
	}
}

/** What the `.gitignore` of [directory] begins with: that of new projects or modules, or nothing. */
internal fun gitignoreFor(
	directory: File,
	project: File,
	ofProject: () -> String,
): String =
	when {
		directory == project -> ofProject()
		listOf("build.gradle.kts", "build.gradle").any { File(directory, it).isFile } -> "/build\n"
		else -> ""
	}
