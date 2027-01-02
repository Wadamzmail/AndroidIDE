package dev.mutwakil.androidide.git

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.actions.filetree.gitignoreFor
import dev.mutwakil.androidide.git.GitFileMenu.Action
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitStatus
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitFileMenuTest {
	@get:Rule
	val folder = TemporaryFolder()

	private val state =
		GitUiState(
			head = "1",
			status =
				GitStatus.EMPTY.copy(
					staged = listOf(FileChange("src/new", ChangeType.ADDED), FileChange("src/a", ChangeType.MODIFIED)),
					unstaged = listOf(FileChange("src/a", ChangeType.MODIFIED)),
					untracked = listOf(FileChange("src/b", ChangeType.UNTRACKED), FileChange("srcs/c", ChangeType.UNTRACKED)),
					conflicted = listOf(FileChange("lib/d", ChangeType.CONFLICTED)),
				),
		)

	private fun actions(
		path: String,
		isDirectory: Boolean = false,
		hasGitignore: Boolean = false,
	) = GitFileMenu(state, listOf(path), isDirectory, hasGitignore).actions

	@Test
	fun `a file has what can be done with it`() {
		assertThat(actions("other")).containsExactly(Action.HISTORY, Action.ANNOTATE)
		assertThat(actions("src/a")).containsExactly(Action.COMMIT, Action.DIFF, Action.HISTORY, Action.ANNOTATE, Action.ROLLBACK)
		assertThat(actions("src/b")).containsExactly(Action.COMMIT, Action.ADD, Action.IGNORE, Action.DIFF)
		assertThat(actions("src/new")).containsExactly(Action.COMMIT, Action.DIFF, Action.ROLLBACK)
	}

	@Test
	fun `a directory has what is in it, and not in one whose name begins the same`() {
		val menu = GitFileMenu(state, listOf("src"), isDirectory = true, hasGitignore = true)
		assertThat(menu.changed.map { it.path }).containsExactly("src/new", "src/a")
		assertThat(menu.untracked.map { it.path }).containsExactly("src/b")
		assertThat(actions("lib", isDirectory = true)).containsExactly(Action.RESOLVE, Action.CREATE_GITIGNORE)
	}

	@Test
	fun `a row for several directories has what is in all of them`() {
		val menu = GitFileMenu(state, listOf("src", "srcs"), isDirectory = true, hasGitignore = true)
		assertThat(menu.untracked.map { it.path }).containsExactly("src/b", "srcs/c")
	}

	@Test
	fun `the repository has all, and cannot be ignored`() {
		val menu = GitFileMenu(state, listOf(""), isDirectory = true, hasGitignore = true)
		assertThat(menu.untracked).hasSize(2)
		assertThat(menu.actions).doesNotContain(Action.IGNORE)
		assertThat(menu.actions).doesNotContain(Action.CREATE_GITIGNORE)
	}

	@Test
	fun `a new gitignore fits its directory`() {
		val module = folder.newFolder("app")
		File(module, "build.gradle").createNewFile()
		assertThat(gitignoreFor(folder.root, folder.root) { "all" }).isEqualTo("all")
		assertThat(gitignoreFor(module, folder.root) { "all" }).isEqualTo("/build\n")
		assertThat(gitignoreFor(folder.newFolder("docs"), folder.root) { "all" }).isEmpty()
	}
}
