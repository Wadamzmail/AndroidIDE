package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.GitWorkTree.ConflictSide
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class GitConflictsTest {
	@get:Rule
	val git = GitTestRepository()

	private suspend fun conflict() {
		git.commit("base", "a" to "base\n", "gone" to "1\n", "other" to "1\n")
		git.repo.branches.create("feature")
		git.commit("theirs", "a" to "theirs\n", "gone" to "2\n", "added" to "1\n")
		git.repo.branches.checkout("main")
		git.commit("ours", "a" to "ours\n", "gone" to null)
		val result = git.repo.integration.merge("feature")
		assertThat((result as GitResult.Conflicts).paths).containsExactly("a", "gone")
	}

	@Test
	fun `a side of a conflict is taken whole, also one that deleted the file`() =
		runTest {
			conflict()
			git.repo.workTree.resolveWith(listOf("a", "gone"), ConflictSide.OURS)
			assertThat(git.file("a").readText()).isEqualTo("ours\n")
			assertThat(git.file("gone").exists()).isFalse()
			assertThat(git.repo.workTree.conflicts()).isEmpty()

			assertThat(git.repo.integration.continueOperation()).isEqualTo(GitResult.Done)
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.NONE)
			assertThat(
				git.repo.history
					.commit("HEAD")
					.isMerge,
			).isTrue()
		}

	@Test
	fun `their side of a conflict brings back a file that ours deleted`() =
		runTest {
			conflict()
			git.repo.workTree.resolveWith(listOf("a", "gone"), ConflictSide.THEIRS)
			assertThat(git.file("a").readText()).isEqualTo("theirs\n")
			assertThat(git.file("gone").readText()).isEqualTo("2\n")
		}

	@Test
	fun `a commit with conflicts left is refused`() =
		runTest {
			conflict()
			val error = runCatching { git.repo.workTree.commit(CommitRequest("merge", listOf("a"))) }.exceptionOrNull()
			assertThat((error as GitException.UnresolvedConflicts).paths).containsExactly("a", "gone")
		}

	@Test
	fun `aborting a merge keeps local changes that it did not touch`() =
		runTest {
			git.commit("base", "a" to "base\n", "other" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "theirs\n", "added" to "1\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "ours\n")
			git.write("other", "local\n")
			git.repo.integration.merge("feature")

			git.repo.integration.abort()

			assertThat(git.file("a").readText()).isEqualTo("ours\n")
			assertThat(git.file("other").readText()).isEqualTo("local\n")
			assertThat(git.file("added").exists()).isFalse()
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.NONE)
		}

	@Test
	fun `a conflicting file that is not text stays as ours on the disk`() =
		runTest {
			git.commit("base", "icon" to "\u0000base", "gone" to "\u0000base")
			git.repo.branches.create("feature")
			git.commit("theirs", "icon" to "\u0000their icon", "gone" to "\u0000changed")
			git.repo.branches.checkout("main")
			git.commit("ours", "icon" to "\u0000our own icon", "gone" to null)

			val result = git.repo.integration.merge("feature")

			assertThat((result as GitResult.Conflicts).paths).containsExactly("gone", "icon")
			assertThat(git.file("icon").readText()).isEqualTo("\u0000our own icon")
			assertThat(git.file("gone").readText()).isEqualTo("\u0000changed")
		}

	@Test
	fun `local changes come back after a rebase that stopped, also if the repository was closed meanwhile`() =
		runTest {
			git.commit("base", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "theirs\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "ours!\n")
			git.write("b", "local change\n")
			assertThat(git.repo.integration.rebase("feature")).isEqualTo(GitResult.Conflicts(listOf("a")))

			JGitRepository(git.dir).use { repo ->
				repo.workTree.resolve("a", "both\n")
				assertThat(repo.integration.continueOperation()).isEqualTo(GitResult.Done)
				assertThat(repo.stashes.list()).isEmpty()
			}
			assertThat(git.file("b").readText()).isEqualTo("local change\n")
			assertThat(git.subjects()).containsExactly("ours", "theirs", "base").inOrder()
		}

	@Test
	fun `a commit that nothing is left of is left out of a rebase`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "theirs\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "ours!\n")
			git.commit("next", "b" to "1\n")
			git.repo.integration.rebase("feature")

			git.repo.workTree.resolveWith(listOf("a"), ConflictSide.OURS)

			assertThat(git.repo.integration.continueOperation()).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("next", "theirs", "base").inOrder()
		}

	@Test
	fun `a rebase over a file that is not tracked is refused, and local changes come back`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "new" to "1\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "b" to "1\n")
			git.write("new", "mine\n")
			git.write("a", "local change\n")

			assertThat(git.repo.integration.rebase("feature")).isEqualTo(GitResult.LocalChanges(listOf("new")))

			assertThat(git.file("new").readText()).isEqualTo("mine\n")
			assertThat(git.file("a").readText()).isEqualTo("local change\n")
			assertThat(git.repo.stashes.list()).isEmpty()
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.NONE)
		}
}
