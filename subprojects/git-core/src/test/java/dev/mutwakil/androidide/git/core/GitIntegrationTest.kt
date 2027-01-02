package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitHead
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitTag
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.ResetMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.RebaseCommand
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.errors.MissingObjectException
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException

class GitIntegrationTest {
	@get:Rule
	val git = GitTestRepository()

	private val integration
		get() = git.repo.integration

	private suspend fun fourCommits() = listOf("one", "two", "three", "four").map { git.commit(it, it to it) }

	@Test
	fun `merging tells whether there was anything to do`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("feature", "a" to "2")
			git.repo.branches.checkout("main")

			assertThat(integration.merge("feature", MergeOptions(squash = true))).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("base")
			git.repo.workTree.discardAll()
			assertThat(integration.merge("feature")).isEqualTo(GitResult.Done)
			assertThat(integration.merge("feature")).isEqualTo(GitResult.UpToDate)
		}

	@Test
	fun `a merge is by the default author, if the repository names no other`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("feature", "b" to "1")
			git.repo.branches.checkout("main")
			val config = git.file(".git/config")
			config.writeText(config.readText().replace("Tester", "").replace(Regex("(?m)^\\s*(name|email) =.*$"), ""))

			GitIdentity.setDefault(GitAuthor("Default", "default@example.com"))
			integration.merge("feature", MergeOptions(fastForward = MergeOptions.FastForward.NEVER))

			val merge = git.repo.history.commit("HEAD")
			assertThat(merge.isMerge).isTrue()
			assertThat(merge.authorName to merge.authorEmail).isEqualTo("Default" to "default@example.com")
		}

	@Test
	fun `a merge that would overwrite local changes is refused`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("feature", "a" to "2")
			git.repo.branches.checkout("main")
			git.write("a", "local")

			assertThat(integration.merge("feature")).isEqualTo(GitResult.LocalChanges(listOf("a")))
			assertThat(git.file("a").readText()).isEqualTo("local")
		}

	@Test
	fun `rebasing keeps local changes`() =
		runTest {
			git.commit("base", "a" to "1", "b" to "1")
			git.repo.branches.create("feature")
			git.commit("feature", "c" to "1")
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "2")
			git.repo.branches.checkout("feature")
			git.write("b", "local")

			assertThat(integration.rebase("main")).isEqualTo(GitResult.Done)

			assertThat(git.subjects()).containsExactly("feature", "main", "base").inOrder()
			assertThat(git.file("b").readText()).isEqualTo("local")
			assertThat(git.repo.stashes.list()).isEmpty()
		}

	private suspend fun conflictingRebase(): GitResult {
		git.commit("base", "a" to "1\n", "b" to "1")
		git.repo.branches.create("feature")
		git.commit("feature", "a" to "feature\n")
		git.repo.branches.checkout("main")
		git.commit("main", "a" to "main\n")
		git.repo.branches.checkout("feature")
		git.write("b", "local")
		return integration.rebase("main")
	}

	@Test
	fun `a rebase goes on after a conflict and restores local changes at the end`() =
		runTest {
			assertThat(conflictingRebase()).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.REBASING)
			assertThat(git.repo.stashes.list()).hasSize(1)

			git.repo.workTree.resolve("a", "both\n")
			assertThat(integration.continueOperation()).isEqualTo(GitResult.Done)

			assertThat(git.subjects()).containsExactly("feature", "main", "base").inOrder()
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.NONE)
			assertThat(git.file("b").readText()).isEqualTo("local")
			assertThat(git.repo.stashes.list()).isEmpty()
		}

	@Test
	fun `aborting a rebase restores everything`() =
		runTest {
			conflictingRebase()
			assertThat(integration.abort()).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("feature", "base").inOrder()
			assertThat(git.file("a").readText()).isEqualTo("feature\n")
			assertThat(git.file("b").readText()).isEqualTo("local")
		}

	@Test
	fun `skipping leaves the commit out`() =
		runTest {
			conflictingRebase()
			assertThat(integration.skip(git.repo.getStatus().stop!!)).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("main", "base").inOrder()
			assertThat(git.file("b").readText()).isEqualTo("local")
		}

	@Test
	fun `only the commit that was shown is left out`() =
		runTest {
			git.commit("base", "a" to "0\n", "b" to "0\n")
			git.repo.branches.create("feature")
			git.commit("one", "a" to "1\n")
			git.commit("two", "b" to "1\n")
			git.commit("three", "a" to "11\n")
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "222\n", "b" to "222\n")
			git.repo.branches.checkout("feature")
			assertThat(integration.rebase("main")).isInstanceOf(GitResult.Conflicts::class.java)
			val first = git.repo.getStatus().stop!!

			assertThat(integration.skip(first)).isEqualTo(GitResult.Conflicts(listOf("b")))
			val second = git.repo.getStatus().stop!!
			assertThat(runCatching { integration.skip(first) }.exceptionOrNull()).isInstanceOf(GitException.RebaseMoved::class.java)
			assertThat(git.repo.getStatus().conflicted.map { it.path }).containsExactly("b")

			assertThat(integration.skip(second)).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(integration.skip(git.repo.getStatus().stop!!)).isEqualTo(GitResult.Done)
			assertThat(git.repo.getStatus().stop).isNull()
		}

	@Test
	fun `nothing is reverted if one of the commits cannot be`() =
		runTest {
			val root = git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "b" to "1\n")
			git.repo.branches.checkout("main")
			git.merge("feature")
			val last = git.commit("last", "c" to "1\n")
			for (other in listOf(root.hash, "HEAD~1")) {
				val failure = runCatching { integration.revert(listOf(last.hash, other)) }.exceptionOrNull()
				assertThat(failure).isInstanceOf(GitException.CannotRevert::class.java)
				assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(last.hash)
			}
		}

	@Test
	fun `conflicts of a squashed merge that git began are told from those of a stash`() =
		runTest {
			git.commit("first", "a" to "1\n", "gone" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "22\n", "gone" to null)
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "333\n", "gone" to "333\n")
			runCatching { git.run("merge", "--squash", "feature") }
			val status = git.repo.getStatus()
			assertThat(status.conflicted.map { it.path }).containsExactly("a", "gone")
			assertThat(status.isOfSquash).isTrue()

			val message = git.file(".git/SQUASH_MSG").readText()
			val written = git.file(".git/SQUASH_MSG").lastModified()
			git.run("reset", "--hard")

			// The second is what the squashed merge had too
			for (mine in listOf("4444\n", "22\n")) {
				git.write("a", mine)
				git.run("stash")
				git.commit("more", "a" to "5$mine")
				runCatching { git.run("stash", "pop") }
				// As another git can leave it
				git.write(".git/SQUASH_MSG", message)
				git.file(".git/SQUASH_MSG").setLastModified(written - 2000)
				assertThat(git.repo.getStatus().conflicted.map { it.path }).containsExactly("a")
				assertThat(git.repo.getStatus().isOfSquash).isFalse()
				git.run("reset", "--hard")
			}

			// Also if the time does not tell it, as when the log of HEAD is gone
			git.write("a", "4444\n")
			git.run("stash")
			git.commit("last", "a" to "666666\n")
			runCatching { git.run("stash", "pop") }
			git.file(".git/logs/HEAD").delete()
			git.write(".git/SQUASH_MSG", message)
			assertThat(git.repo.getStatus().conflicted.map { it.path }).containsExactly("a")
			assertThat(git.repo.getStatus().isOfSquash).isFalse()
		}

	@Test
	fun `a file in place of a directory is a conflict of the squashed merge too`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "22\n", "dir" to "theirs\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "333\n", "dir/file" to "ours\n")
			runCatching { git.run("merge", "--squash", "feature") }
			val status = git.repo.getStatus()
			assertThat(status.conflicted.map { it.path }).containsExactly("a", "dir~feature")
			assertThat(status.isOfSquash).isTrue()
		}

	@Test
	fun `a file with a tilde in its name is not taken for another one`() =
		runTest {
			git.commit("first", "a~save" to "1\n", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a~save" to "22\n", "a" to "stash\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a~save" to "333\n")
			runCatching { git.run("merge", "--squash", "feature") }
			val message = git.file(".git/SQUASH_MSG").readText()
			git.run("reset", "--hard")
			git.write("a~save", "stash\n")
			git.run("stash")
			git.commit("more", "a~save" to "55555\n")
			runCatching { git.run("stash", "pop") }
			git.file(".git/logs/HEAD").delete()
			git.write(".git/SQUASH_MSG", message)
			assertThat(git.repo.getStatus().conflicted.map { it.path }).containsExactly("a~save")
			assertThat(git.repo.getStatus().isOfSquash).isFalse()
		}

	@Test
	fun `an interactive rebase never loses a commit made after its steps were read`() =
		runTest {
			git.commit("one", "a" to "1")
			git.commit("two", "b" to "1")
			val steps = integration.rebaseSteps("HEAD")
			git.commit("three", "c" to "1")

			val failure = runCatching { integration.rebaseInteractively(steps) }.exceptionOrNull()

			assertThat(failure).isInstanceOf(GitException.HistoryMoved::class.java)
			assertThat(git.repo.history.commit("HEAD").subject).isEqualTo("three")
		}

	@Test
	fun `an interactive rebase reorders, rewords, squashes and drops`() =
		runTest {
			git.commit("base", "base" to "1")
			val (one, _, _, _) = fourCommits()
			val steps = integration.rebaseSteps(one.hash)
			assertThat(steps.map { it.commit.subject }).containsExactly("one", "two", "three", "four").inOrder()

			val result =
				integration.rebaseInteractively(
					listOf(
						steps[3].copy(action = RebaseAction.REWORD, message = "FOUR"),
						steps[0],
						steps[1].copy(action = RebaseAction.SQUASH, message = "one and two"),
						steps[2].copy(action = RebaseAction.DROP),
					),
				)

			assertThat(result).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("one and two", "FOUR", "base").inOrder()
			assertThat(git.file("three").exists()).isFalse()
			assertThat(git.file("two").exists()).isTrue()
		}

	@Test
	fun `a fixup keeps the message of the commit before it`() =
		runTest {
			git.commit("base", "base" to "1")
			val steps = integration.rebaseSteps(fourCommits().first().hash)
			integration.rebaseInteractively(steps.map { if (it.commit.subject == "two") it.copy(action = RebaseAction.FIXUP) else it })
			assertThat(git.subjects()).containsExactly("four", "three", "one", "base").inOrder()
		}

	@Test
	fun `a rebase that stops to edit goes on with the steps that are left`() =
		runTest {
			git.commit("base", "base" to "1")
			val steps = integration.rebaseSteps(fourCommits().first().hash)
			val edited =
				steps.map {
					when (it.commit.subject) {
						"two" -> it.copy(action = RebaseAction.EDIT)
						"four" -> it.copy(action = RebaseAction.REWORD, message = "4")
						else -> it
					}
				}
			assertThat(integration.rebaseInteractively(edited)).isEqualTo(GitResult.StoppedForEdit)
			assertThat(git.subjects().first()).isEqualTo("two")

			assertThat(integration.continueOperation()).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("4", "three", "two", "one", "base").inOrder()
		}

	@Test
	fun `what is changed at a commit that a rebase stopped at goes into it`() =
		runTest {
			git.commit("base", "base" to "1")
			git.commit("one", "one" to "1")
			git.commit("two", "two" to "1")
			val steps = integration.rebaseSteps("HEAD~1")
			val edited = steps.mapIndexed { i, step -> if (i == 0) step.copy(action = RebaseAction.EDIT) else step }
			assertThat(integration.rebaseInteractively(edited)).isEqualTo(GitResult.StoppedForEdit)

			git.write("one", "changed")
			assertThat(integration.continueOperation()).isEqualTo(GitResult.Done)

			assertThat(git.subjects()).containsExactly("two", "one", "base").inOrder()
			assertThat(
				git.repo.history
					.content("one", GitVersion.Commit("HEAD~1"))!!
					.decodeToString(),
			).isEqualTo("changed")
			assertThat(git.paths()).isEmpty()
		}

	@Test
	fun `a squashed commit that changes nothing leaves the others as they are`() =
		runTest {
			git.commit("base", "base" to "1")
			git.commit("one", "one" to "1")
			git.commit("two", "two" to "1")
			git.commit("three", "three" to "1")
			git.commit("undo", "three" to null)
			git.commit("three again", "three" to "1")
			val steps = integration.rebaseSteps("HEAD~4").associateBy { it.commit.subject }

			integration.rebaseInteractively(
				listOf(
					steps.getValue("one"),
					steps.getValue("two").copy(action = RebaseAction.REWORD, message = "2"),
					steps.getValue("three").copy(action = RebaseAction.REWORD, message = "3"),
					steps.getValue("undo").copy(action = RebaseAction.DROP),
					steps.getValue("three again").copy(action = RebaseAction.SQUASH, message = "all of three"),
				),
			)

			assertThat(git.subjects()).containsExactly("all of three", "2", "one", "base").inOrder()
			assertThat(git.file("three").exists()).isTrue()
		}

	@Test
	fun `a squashed commit that changes nothing still names its group`() =
		runTest {
			for (action in listOf(RebaseAction.SQUASH, RebaseAction.FIXUP)) {
				val base = git.commit("base", "base" to action.name)
				git.commit("one", "one" to action.name)
				git.commit("two", "two" to action.name)
				git.commit("undo", "two" to null)
				git.commit("two again", "two" to action.name)
				val (one, two, undo, again) = integration.rebaseSteps("HEAD~3")

				integration.rebaseInteractively(
					listOf(one, two.copy(action = action), undo.copy(action = RebaseAction.DROP), again.copy(action = RebaseAction.SQUASH, message = "combined")),
				)

				assertThat(git.subjects().take(2)).containsExactly("combined", "base").inOrder()
				assertThat(git.repo.history.commit("HEAD~1").hash).isEqualTo(base.hash)
				assertThat(git.file("two").readText()).isEqualTo(action.name)
			}
		}

	@Test
	fun `a reset changes nothing if the index is locked`() =
		runTest {
			val first = git.commit("first", "a" to "1", "gone" to "1")
			val second = git.commit("second", "a" to "22", "gone" to null, "b" to "1")
			git.write("b", "mine")
			val index = git.file(".git/index").readBytes()
			val lock = git.file(".git/index.lock").apply { createNewFile() }

			for (mode in listOf(ResetMode.MIXED, ResetMode.HARD)) {
				assertThat(runCatching { integration.reset(first.hash, mode) }.exceptionOrNull()).isInstanceOf(GitException.Locked::class.java)
				assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(second.hash)
				assertThat(git.file(".git/index").readBytes()).isEqualTo(index)
				assertThat(git.file("a").readText()).isEqualTo("22")
				assertThat(git.file("b").readText()).isEqualTo("mine")
				assertThat(git.file("gone").exists()).isFalse()
			}
			lock.delete()

			integration.reset(first.hash, ResetMode.MIXED)
			assertThat(git.file("a").readText()).isEqualTo("22")
			git.run("diff", "--cached", "--exit-code", first.hash)
			assertThat(git.repo.getStatus().run { unstaged.map { it.path } to untracked.map { it.path } }).isEqualTo(listOf("a", "gone") to listOf("b"))

			integration.reset(second.hash, ResetMode.SOFT)
			integration.reset(second.hash, ResetMode.HARD)
			assertThat(git.repo.getStatus().isClean).isTrue()
			assertThat(git.file("b").readText()).isEqualTo("1")
			git.run("diff", "HEAD", "--exit-code")
		}

	@Test
	fun `commits are reworded, squashed and dropped by hash`() =
		runTest {
			git.commit("base", "base" to "1")
			val (one, two, _, four) = fourCommits()

			integration.reword(four.hash, "last")
			integration.reword(two.hash, "TWO")
			assertThat(git.subjects()).containsExactly("last", "three", "TWO", "one", "base").inOrder()

			val hashes =
				git.repo.history
					.commitsBetween(null, "HEAD")
					.associate { it.subject to it.hash }
			integration.squash(setOf(hashes.getValue("last"), one.hash), "ends")
			assertThat(git.subjects()).containsExactly("three", "TWO", "ends", "base").inOrder()

			integration.dropCommits(setOf(git.repo.history.commit("HEAD").hash))
			assertThat(git.subjects()).containsExactly("TWO", "ends", "base").inOrder()
			assertThat(git.file("three").exists()).isFalse()
		}

	@Test
	fun `the history cannot be edited from the first commit or over a merge`() =
		runTest {
			val first = git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			val feature = git.commit("feature", "b" to "1")
			git.repo.branches.checkout("main")
			val main = git.commit("main", "a" to "2")
			integration.merge("feature")

			for (hash in listOf(first.hash, main.hash, feature.hash)) {
				assertThat(runCatching { integration.rebaseSteps(hash) }.exceptionOrNull()).isInstanceOf(GitException.CannotEditHistory::class.java)
			}
		}

	@Test
	fun `cherry-picking and reverting`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			val picked = git.commit("picked", "b" to "1")
			git.repo.branches.checkout("main")

			assertThat(integration.cherryPick(listOf(picked.hash))).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("picked", "base").inOrder()
			assertThat(integration.revert(listOf("HEAD"))).isEqualTo(GitResult.Done)
			assertThat(git.file("b").exists()).isFalse()
			assertThat(git.subjects().first()).isEqualTo("Revert \"picked\"")
		}

	@Test
	fun `a cherry-pick with conflicts goes on with the author of the commit`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			git.write("a", "2\n")
			val author = GitAuthor("Somebody", "somebody@example.com")
			val picked = git.repo.workTree.commit(CommitRequest("picked", listOf("a"), author = author))
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "3\n")

			assertThat(integration.cherryPick(listOf(picked.hash))).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.CHERRY_PICKING)
			git.repo.workTree.resolve("a", "4\n")
			integration.continueOperation()

			val last = git.repo.history.commit("HEAD")
			assertThat(GitAuthor(last.authorName, last.authorEmail)).isEqualTo(author)
			assertThat(git.subjects()).containsExactly("picked", "main", "base").inOrder()
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.NONE)
		}

	@Test
	fun `picking several commits goes on with the others after a conflict`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			val picked = listOf(git.commit("one", "a" to "2\n"), git.commit("two", "b" to "1"), git.commit("three", "c" to "1"))
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "3\n")

			assertThat(integration.cherryPick(picked.map { it.hash })).isEqualTo(GitResult.Conflicts(listOf("a")))
			git.repo.workTree.resolve("a", "4\n")
			assertThat(integration.continueOperation()).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("three", "two", "one", "main", "base").inOrder()
			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
		}

	@Test
	fun `aborting a cherry-pick forgets the commits after it`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			val picked = listOf(git.commit("one", "a" to "2\n"), git.commit("two", "b" to "1"))
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "3\n")
			integration.cherryPick(picked.map { it.hash })

			integration.abort()

			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
			assertThat(git.subjects()).containsExactly("main", "base").inOrder()
			assertThat(git.file("a").readText()).isEqualTo("3\n")
		}

	@Test
	fun `resetting softly keeps the changes`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			git.commit("second", "a" to "2")
			// Not if there is another commit by now
			val second = git.repo.history.commit("HEAD").hash
			assertThat(runCatching { integration.reset(first.hash, ResetMode.SOFT, GitHead("refs/heads/main", first.hash)) }.exceptionOrNull())
				.isInstanceOf(GitException.HeadChanged::class.java)
			integration.reset(first.hash, ResetMode.SOFT, GitHead("refs/heads/main", second))
			assertThat(git.subjects()).containsExactly("first")
			assertThat(git.file("a").readText()).isEqualTo("2")
			integration.reset(first.hash, ResetMode.HARD)
			assertThat(git.file("a").readText()).isEqualTo("1")
		}

	@Test
	fun `a reset is refused if another branch or a first commit came meanwhile`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")

			suspend fun isRefused(expected: GitHead) =
				runCatching { integration.reset(first.hash, ResetMode.HARD, expected) }.exceptionOrNull() is GitException.HeadChanged

			// At the same commit
			git.repo.branches.create("other")
			assertThat(isRefused(GitHead("refs/heads/main", second.hash))).isTrue()
			git.repo.branches.checkout(second.hash)
			assertThat(isRefused(GitHead("refs/heads/other", second.hash))).isTrue()
			// The branch had no commit when it was looked at
			git.repo.branches.checkout("other")
			assertThat(isRefused(GitHead("refs/heads/other", null))).isTrue()
			assertThat(git.file("a").readText()).isEqualTo("22")

			git.run("checkout", "-q", "--orphan", "new")
			assertThat(isRefused(GitHead("refs/heads/new", second.hash))).isTrue()
			integration.reset(first.hash, ResetMode.HARD, GitHead("refs/heads/new", null))
			assertThat(git.subjects()).containsExactly("first")
			assertThat(git.file("a").readText()).isEqualTo("1")
		}

	@Test
	fun `a reset does not move a branch that was checked out after it looked`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			git.repo.branches.create("other")

			for (mode in ResetMode.entries) {
				val seen = GitHead("refs/heads/main", second.hash)
				val failure = runCatching { integration.resetTo(ObjectId.fromString(first.hash), mode, seen) }.exceptionOrNull()
				assertThat(failure).isInstanceOf(GitException.HeadChanged::class.java)
				// Nor one that got another commit
				val moved = runCatching { integration.resetTo(ObjectId.fromString(first.hash), mode, GitHead("refs/heads/other", first.hash)) }
				assertThat(moved.exceptionOrNull()).isInstanceOf(GitException.HistoryMoved::class.java)
			}
			for (branch in listOf("main", "other")) assertThat(git.repo.history.commit("refs/heads/$branch").hash).isEqualTo(second.hash)
			assertThat(git.file("a").readText()).isEqualTo("22")
		}

	/** Lets a reset to [target] fail after it moved HEAD or its branch, when the branch [checkedOut] is checked out already if it is given. */
	private suspend fun failAfterMove(
		target: GitCommit,
		mode: ResetMode,
		moved: File,
		checkedOut: String?,
	): Throwable {
		val tree = Git.open(git.dir).use { it.repository.resolve("${target.hash}^{tree}").name }
		val treeFile = git.file(".git/objects/${tree.take(2)}/${tree.drop(2)}")
		val content = treeFile.readBytes()
		val listener =
			Repository.getGlobalListenerList().addRefsChangedListener {
				if (moved.readText().trim() == target.hash && treeFile.exists()) {
					if (checkedOut != null) git.file(".git/HEAD").writeText("ref: refs/heads/$checkedOut\n")
					// What has to be read next
					check(treeFile.delete())
				}
			}
		try {
			return integration.runCatching { reset(target.hash, mode) }.exceptionOrNull()!!
		} finally {
			listener.remove()
			treeFile.writeBytes(content)
		}
	}

	@Test
	fun `a reset that fails moves its branch back, also if another one was checked out meanwhile`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			git.repo.branches.create("other")
			val main = git.file(".git/refs/heads/main")

			for (mode in listOf(ResetMode.MIXED, ResetMode.HARD)) {
				git.file(".git/HEAD").writeText("ref: refs/heads/main\n")
				val failure = failAfterMove(first, mode, moved = main, checkedOut = "other")

				assertWithMessage("$mode").that(failure).isInstanceOf(MissingObjectException::class.java)
				assertWithMessage("$mode").that(failure.suppressed).isEmpty()
				for (name in listOf("main", "other")) {
					assertWithMessage("$mode, $name").that(git.file(".git/refs/heads/$name").readText().trim()).isEqualTo(second.hash)
				}
			}
		}

	@Test
	fun `a reset without a branch that fails does not move one that was checked out meanwhile`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			// At the commit that the reset goes to
			git.run("branch", "other", first.hash)
			val head = git.file(".git/HEAD")

			for (mode in listOf(ResetMode.MIXED, ResetMode.HARD)) {
				head.writeText("${second.hash}\n")
				val failure = failAfterMove(first, mode, moved = head, checkedOut = "other")

				assertWithMessage("$mode").that(failure).isInstanceOf(MissingObjectException::class.java)
				assertWithMessage("$mode").that(head.readText()).isEqualTo("ref: refs/heads/other\n")
				assertWithMessage("$mode").that(git.file(".git/refs/heads/other").readText().trim()).isEqualTo(first.hash)
			}
		}

	@Test
	fun `a reset without a branch looks at HEAD while it has the lock`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			val head = git.file(".git/HEAD")
			val lock = git.file(".git/HEAD.lock")
			git.run("checkout", "-q", "--detach")

			// What another git does, which has the lock when HEAD is looked at, and then checks out a branch there
			check(lock.createNewFile())
			assertThat(runCatching { integration.reset(first.hash, ResetMode.HARD) }.exceptionOrNull()).isInstanceOf(GitException.Locked::class.java)
			lock.delete()
			assertThat(git.file("a").readText()).isEqualTo("22")
			head.writeText("ref: refs/heads/main\n")
			val seen = GitHead(null, second.hash)
			assertThat(runCatching { integration.resetTo(ObjectId.fromString(first.hash), ResetMode.HARD, seen) }.exceptionOrNull())
				.isInstanceOf(GitException.HeadChanged::class.java)
			assertThat(head.readText()).isEqualTo("ref: refs/heads/main\n")
			assertThat(git.file("a").readText()).isEqualTo("22")

			git.run("checkout", "-q", "--detach")
			integration.reset(first.hash, ResetMode.HARD)
			assertThat(head.readText().trim()).isEqualTo(first.hash)
			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(git.file(".git/logs/HEAD").readLines().last()).endsWith("reset: moving to ${first.hash}")
		}

	@Test
	fun `a reset changes nothing if the log of HEAD cannot be written`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			git.run("checkout", "-q", "--detach")
			val head = git.file(".git/HEAD")
			git.file(".git/logs/HEAD").apply {
				delete()
				mkdir()
			}

			for (mode in ResetMode.entries) {
				assertWithMessage("$mode").that(runCatching { integration.reset(first.hash, mode) }.isFailure).isTrue()
				assertWithMessage("$mode").that(head.readText().trim()).isEqualTo(second.hash)
				assertWithMessage("$mode").that(git.file("a").readText()).isEqualTo("22")
				assertWithMessage("$mode").that(git.repo.getStatus().run { changes + untracked }).isEmpty()
				assertWithMessage("$mode").that(git.file(".git/HEAD.lock").exists()).isFalse()
			}
		}

	@Test
	fun `a reset without a branch that fails is moved back`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			val second = git.commit("second", "a" to "22")
			git.run("checkout", "-q", "--detach")
			val head = git.file(".git/HEAD")

			failAfterMove(first, ResetMode.HARD, moved = head, checkedOut = null)

			assertThat(head.readText().trim()).isEqualTo(second.hash)
			assertThat(git.file(".git/refs/heads/main").readText().trim()).isEqualTo(second.hash)
		}

	@Test
	fun `a checkout over local changes is refused, smart or forced`() =
		runTest {
			git.commit("base", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("feature", "a" to "1\n2\n3\n4\n5\n")
			git.repo.branches.checkout("main")
			git.write("a", "0\n1\n")

			val branches = git.repo.branches
			assertThat(branches.checkout("feature")).isEqualTo(GitResult.LocalChanges(listOf("a")))
			assertThat(branches.current()!!.name).isEqualTo("main")

			val smart = branches.checkout("feature", CheckoutMode.SMART)
			assertThat(branches.current()!!.name).isEqualTo("feature")
			if (smart is GitResult.StashNotRestored) assertThat(git.repo.stashes.list()).hasSize(1)

			git.repo.workTree.discardAll()
			git.write("a", "x\n")
			assertThat(branches.checkout("main", CheckoutMode.FORCE)).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("1\n")
		}

	@Test
	fun `branches are created, renamed and deleted`() =
		runTest {
			git.commit("base", "a" to "1")
			val branches = git.repo.branches
			branches.create("one", checkout = false)
			branches.create("two")
			git.commit("two", "a" to "2")
			branches.checkout("main")
			branches.rename("one", "uno")

			assertThat(branches.list().map { it.name }).containsExactly("main", "two", "uno")
			assertThat(branches.recent()).containsExactly("two")
			assertThat(branches.isMerged("uno")).isTrue()
			assertThat(branches.isMerged("two")).isFalse()
			branches.delete("two")
			assertThat(branches.list().map { it.name }).containsExactly("main", "uno")
		}

	@Test
	fun `a tag or a commit is checked out without a branch`() =
		runTest {
			val first = git.commit("base", "a" to "1")
			git.commit("second", "a" to "2")
			git.repo.branches.createTag("v1", first.hash, "Version 1", GitTestRepository.AUTHOR)
			assertThat(
				git.repo.branches
					.tags()
					.single(),
			).isEqualTo(
				GitTag("v1", first.hash, "Version 1"),
			)

			git.repo.branches.checkout("v1")
			assertThat(git.repo.branches.current()).isNull()
			assertThat(git.file("a").readText()).isEqualTo("1")
		}

	@Test
	fun `stashes are listed, compared, restored and dropped`() =
		runTest {
			git.commit("base", "a" to "1")
			assertThat(git.repo.stashes.create("nothing")).isFalse()
			git.write("a", "22")
			assertThat(git.repo.stashes.create("it's {mine}")).isTrue()
			assertThat(git.file("a").readText()).isEqualTo("1")

			val stash =
				git.repo.stashes
					.list()
					.single()
			assertThat(stash.message).isEqualTo("On main: it's {mine}")
			assertThat(
				git.repo.stashes
					.changes(stash)
					.map { it.path },
			).containsExactly("a")

			assertThat(git.repo.stashes.apply(git.repo.stashes.list().first().hash, drop = true)).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("22")
			assertThat(git.repo.stashes.list()).isEmpty()
			assertThat(git.repo.history.content("a", GitVersion.WorkTree)!!.decodeToString()).isEqualTo("22")
		}

	@Test
	fun `a branch is merged even if a tag has its name`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.createTag("feature", "HEAD")
			git.repo.branches.create("feature")
			git.commit("second", "new" to "1")
			git.repo.branches.checkout("main")

			assertThat(git.repo.integration.merge("feature")).isEqualTo(GitResult.Done)

			assertThat(git.file("new").exists()).isTrue()
		}

	/** Runs [block] as after the app was closed and opened again. */
	private suspend fun reopened(block: suspend (GitRepository) -> Unit) = JGitRepository(git.dir).use { block(it) }

	/** On `main`, with three commits of `feature` of which only the first conflicts. */
	private suspend fun commitsToPick(): List<String> {
		git.commit("base", "a" to "1\n")
		git.repo.branches.create("feature")
		val picked = listOf(git.commit("one", "a" to "22\n"), git.commit("two", "b" to "1"), git.commit("three", "c" to "1"))
		git.repo.branches.checkout("main")
		git.commit("main", "a" to "333\n")
		return picked.map { it.hash }
	}

	@Test
	fun `the commits that wait are known after a restart`() =
		runTest {
			assertThat(integration.cherryPick(commitsToPick())).isEqualTo(GitResult.Conflicts(listOf("a")))
			git.repo.workTree.resolve("a", "4444\n")

			reopened { assertThat(it.integration.continueOperation()).isEqualTo(GitResult.Done) }

			assertThat(git.subjects()).containsExactly("three", "two", "one", "main", "base").inOrder()
		}

	@Test
	fun `another operation is refused while one is not finished, and takes nothing from it`() =
		runTest {
			integration.cherryPick(commitsToPick())

			val attempts =
				listOf<suspend () -> Any>(
					{ integration.merge("nowhere") },
					{ integration.merge("feature") },
					{ integration.rebase("feature") },
					{ integration.cherryPick(listOf("feature")) },
					{ integration.revert(listOf("HEAD")) },
					{ integration.reword("HEAD", "other") },
				)
			for (attempt in attempts) {
				assertThat(runCatching { attempt() }.exceptionOrNull()).isInstanceOf(GitException.OperationUnfinished::class.java)
			}

			git.repo.workTree.resolve("a", "4444\n")
			integration.continueOperation()
			assertThat(git.subjects()).containsExactly("three", "two", "one", "main", "base").inOrder()
		}

	@Test
	fun `what waits is forgotten if the operation ended in another way`() =
		runTest {
			val picked = commitsToPick()
			integration.cherryPick(picked)
			integration.reset("HEAD", ResetMode.HARD)
			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)

			integration.cherryPick(picked)
			// As in the terminal
			Git.open(git.dir).use { it.reset().setMode(ResetCommand.ResetType.HARD).call() }
			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
			assertThat(git.subjects()).containsExactly("main", "base").inOrder()
		}

	@Test
	fun `nothing goes on after a commit that cannot be reverted`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("theirs", "b" to "1")
			git.repo.branches.checkout("main")
			val ours = git.commit("ours", "c" to "1").hash
			git.merge("feature")

			assertThat(runCatching { integration.revert(listOf("HEAD", ours)) }.isFailure).isTrue()

			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
			assertThat(git.file("c").exists()).isTrue()
		}

	@Test
	fun `commits can be named by where they are`() =
		runTest {
			git.commit("base", "a" to "1")
			git.commit("one", "b" to "1")
			val two = git.commit("two", "c" to "1").hash
			git.commit("three", "d" to "1")

			integration.reword("HEAD~2", "first")
			assertThat(git.subjects()).containsExactly("three", "two", "first", "base").inOrder()
			integration.squash(setOf("HEAD", "HEAD~1"), "both")
			assertThat(git.subjects()).containsExactly("both", "first", "base").inOrder()
			integration.revert(listOf("HEAD", "HEAD~1"))
			assertThat(listOf("b", "c", "d").none { git.file(it).exists() }).isTrue()
			integration.dropCommits(setOf("HEAD"))
			assertThat(git.subjects()).hasSize(4)
			assertThat(runCatching { integration.dropCommits(setOf(two)) }.isFailure).isTrue()
		}

	@Test
	fun `a file that is not tracked is not overwritten by dropping the commit that deleted it`() =
		runTest {
			git.commit("base", "a" to "1", "b" to "1")
			val dropped = git.commit("deleted", "a" to null, "b" to "22").hash
			git.write("a", "mine")

			assertThat(integration.dropCommits(setOf(dropped))).isEqualTo(GitResult.LocalChanges(listOf("a")))
			assertThat(git.file("a").readText()).isEqualTo("mine")
			assertThat(git.file("b").readText()).isEqualTo("22")
			assertThat(git.subjects()).containsExactly("deleted", "base").inOrder()

			git.file("a").delete()
			assertThat(integration.dropCommits(setOf(dropped))).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(git.paths()).isEmpty()
		}

	@Test
	fun `a rebase that stopped keeps its messages and the local changes, also after a restart`() =
		runTest {
			git.commit("base", "a" to "1")
			val first = git.commit("one", "b" to "1").hash
			git.commit("two", "c" to "1")
			git.write("a", "local")
			val steps = integration.rebaseSteps(first)

			val stopped =
				integration.rebaseInteractively(
					listOf(steps[0].copy(action = RebaseAction.EDIT), steps[1].copy(action = RebaseAction.REWORD, message = "2nd\n\nwith a body")),
				)
			assertThat(stopped).isEqualTo(GitResult.StoppedForEdit)
			assertThat(runCatching { integration.rebase("main") }.exceptionOrNull()).isInstanceOf(GitException.OperationUnfinished::class.java)
			reopened { assertThat(it.integration.continueOperation()).isEqualTo(GitResult.Done) }

			assertThat(git.subjects()).containsExactly("2nd", "one", "base").inOrder()
			assertThat(git.repo.history.commit("HEAD").message).isEqualTo("2nd\n\nwith a body")
			assertThat(git.file("a").readText()).isEqualTo("local")
		}

	@Test
	fun `a skipped commit takes its message with it`() =
		runTest {
			git.commit("base", "a" to "1\n")
			val dropped = git.commit("dropped", "a" to "22\n").hash
			git.commit("one", "a" to "333\n")
			git.commit("two", "b" to "1")
			val steps = integration.rebaseSteps(dropped)

			val stopped =
				integration.rebaseInteractively(
					listOf(
						steps[0].copy(action = RebaseAction.DROP),
						steps[1].copy(action = RebaseAction.REWORD, message = "new one"),
						steps[2].copy(action = RebaseAction.REWORD, message = "new two"),
					),
				)
			assertThat(stopped).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(integration.skip(git.repo.getStatus().stop!!)).isEqualTo(GitResult.Done)

			assertThat(git.subjects()).containsExactly("new two", "base").inOrder()
		}

	@Test
	fun `aborting a merge leaves what the user staged meanwhile`() =
		runTest {
			git.commit("base", "a" to "1\n", "kept" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "22\n", "new" to "1")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "333\n")
			assertThat(integration.merge("feature")).isEqualTo(GitResult.Conflicts(listOf("a")))
			git.write("mine", "mine")
			git.write("kept", "changed\n")
			git.repo.workTree.add(listOf("mine", "kept"))

			integration.abort()

			assertThat(git.file("a").readText()).isEqualTo("333\n")
			assertThat(git.file("new").exists()).isFalse()
			assertThat(listOf("mine", "kept").map { git.staged(it) }).containsExactly("mine", "changed\n").inOrder()
		}

	@Test
	fun `operations make commits without a wanted signature only if that is allowed`() =
		runTest {
			val picked = commitsToPick()
			git.file(".git/config").appendText("[commit]\n\tgpgsign = true\n")

			assertThat(runCatching { integration.cherryPick(picked.drop(1)) }.exceptionOrNull()).isInstanceOf(GitException.SignatureWanted::class.java)
			assertThat(git.subjects()).containsExactly("main", "base").inOrder()

			integration.allowUnsigned = true
			assertThat(integration.cherryPick(picked.drop(1))).isEqualTo(GitResult.Done)
		}

	@Test
	fun `aborting nothing leaves the stash of an operation that ended elsewhere`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "22\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "333\n", "b" to "1\n")
			git.write("b", "local\n")
			assertThat(integration.rebase("feature")).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(runCatching { git.repo.branches.checkout("feature", CheckoutMode.SMART) }.exceptionOrNull())
				.isInstanceOf(GitException.OperationUnfinished::class.java)
			// As in the terminal
			Git.open(git.dir).use { it.rebase().setOperation(RebaseCommand.Operation.ABORT).call() }

			assertThat(integration.abort()).isEqualTo(GitResult.UpToDate)

			assertThat(git.file("b").readText()).isEqualTo("1\n")
			assertThat(git.repo.stashes.unrestored()?.hash).isEqualTo(git.repo.stashes.list().single().hash)
		}

	private suspend fun squashConflict(emptiesLog: Boolean = false): String {
		git.commit("first", "a" to "1\n", "b" to "1\n", "c" to "1\n")
		git.repo.branches.create("feature")
		git.commit("theirs", "a" to "2\n", "b" to "2\n")
		git.repo.branches.checkout("main")
		val ours = git.commit("ours", "a" to "3\n").hash
		git.write("c", "mine\n")
		if (emptiesLog) git.run("reflog", "expire", "--expire=now", "--all")
		assertThat(integration.merge("feature", MergeOptions(squash = true))).isEqualTo(GitResult.Conflicts(listOf("a")))
		assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
		return ours
	}

	@Test
	fun `a squashed merge with conflicts goes on with a commit that has one parent`() =
		runTest {
			val ours = squashConflict()
			git.repo.workTree.resolve("a", "4\n")
			JGitRepository(git.dir).use { assertThat(it.getStatus().state).isEqualTo(GitOperationState.MERGING) }

			assertThat(integration.continueOperation("squashed")).isEqualTo(GitResult.Done)

			val commit = git.repo.history.commit("HEAD")
			assertThat(commit.parentHashes).containsExactly(ours)
			assertThat(git.repo.history.changes(GitVersion.Commit(ours), GitVersion.Commit("HEAD")).map { it.path }).containsExactly("a", "b")
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
			assertThat(git.file("c").readText()).isEqualTo("mine\n")
		}

	@Test
	fun `a squashed merge with conflicts is aborted, and other changes stay`() =
		runTest {
			val ours = squashConflict()

			assertThat(integration.abort()).isEqualTo(GitResult.Done)

			assertThat(listOf("a", "b", "c").map { git.file(it).readText() }).containsExactly("3\n", "1\n", "mine\n").inOrder()
			assertThat(git.paths()).containsExactly("c", "MODIFIED")
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
			assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(ours)
		}

	@Test
	fun `a squashed merge goes on if the log of HEAD is emptied`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			assertThat(git.file(".git/logs/HEAD").length()).isEqualTo(0)
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)

			assertThat(integration.abort()).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("3\n")
		}

	@Test
	fun `a squashed merge is not forgotten when its conflicts are resolved with an empty log of HEAD`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			git.repo.workTree.resolve("a", "merged\n")

			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
			assertThat(integration.continueOperation("squashed")).isEqualTo(GitResult.Done)
			assertThat(git.subjects().first()).isEqualTo("squashed")
			assertThat(git.file("a").readText()).isEqualTo("merged\n")
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
		}

	@Test
	fun `a squashed merge goes on when the side that deleted the file is taken with an empty log of HEAD`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to null, "b" to "2\n")
			git.repo.branches.checkout("main")
			val ours = git.commit("ours", "a" to "3\n").hash
			assertThat(integration.merge("feature", MergeOptions(squash = true))).isInstanceOf(GitResult.Conflicts::class.java)
			git.run("reflog", "expire", "--expire=now", "--all")
			git.repo.workTree.resolveWith(listOf("a"), GitWorkTree.ConflictSide.THEIRS)

			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
			assertThat(integration.continueOperation("squashed")).isEqualTo(GitResult.Done)
			assertThat(git.file("a").exists()).isFalse()
			assertThat(git.repo.history.commit("HEAD^").hash).isEqualTo(ours)
		}

	@Test
	fun `a resolved squashed merge that was reset elsewhere stays over when the log is emptied again`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			git.repo.workTree.resolve("a", "merged\n")
			git.run("reset", "-q", "--hard")
			git.run("reflog", "expire", "--expire=now", "--all")
			git.write("a", "later\n")
			git.run("add", "a")

			assertThat(integration.abort()).isEqualTo(GitResult.UpToDate)
			assertThat(git.file("a").readText()).isEqualTo("later\n")
		}

	@Test
	fun `the log of HEAD is not begun again while another git moves HEAD`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			val log = git.file(".git/logs/HEAD")
			val lock = git.file(".git/HEAD.lock").apply { createNewFile() }
			git.repo.workTree.markResolved(listOf("a"))
			assertThat(log.length()).isEqualTo(0)

			// Its reset comes now
			assertThat(lock.delete()).isTrue()
			git.run("reset", "-q", "--hard")
			git.write("a", "later\n")
			git.run("add", "a")
			assertThat(integration.abort()).isEqualTo(GitResult.UpToDate)
			assertThat(git.file("a").readText()).isEqualTo("later\n")
		}

	@Test
	fun `a squashed merge goes on after its record could not be written`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			val directory = git.file(".git")
			try {
				Git.open(git.dir).use {
					val squashing = SquashedMerge(it.repository)
					val failure =
						runCatching {
							squashing.beginLog {
								// It has the lock by now, so only the files themselves cannot be written
								squashing.merged().also { directory.setWritable(false) }
							}
						}
					// Not for root, who can write everywhere
					assumeFalse(directory.canWrite())
					assertThat(failure.exceptionOrNull()).isInstanceOf(IOException::class.java)
				}
			} finally {
				directory.setWritable(true)
				git.file(".git/HEAD.lock").delete()
			}
			assertThat(git.file(".git/logs/HEAD").length()).isEqualTo(0)

			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
			assertThat(integration.abort()).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("3\n")
		}

	@Test
	fun `a squashed merge that was reset elsewhere is over, also if its conflicts were resolved with an empty log`() =
		runTest {
			squashConflict()
			git.run("reflog", "expire", "--expire=now", "--all")
			git.repo.workTree.resolve("a", "merged\n")
			git.run("reset", "-q", "--hard")
			git.write("a", "later\n")
			git.run("add", "a")

			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
		}

	@Test
	fun `what waits is not read from half a file, which keeps nothing from working`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			git.commit("second", "a" to "2")
			for (content in listOf("PICK", "PICK\n${first.hash}\n${first.hash}\n${first.hash.take(9)}", "PICK\nx\ny\nz", "")) {
				git.file(".git/ANDROIDIDE_SEQUENCE").writeText(content)
				git.write("a", "3")
				git.repo.workTree.add(listOf("a"))
				integration.reset("HEAD", ResetMode.HARD)

				assertWithMessage(content).that(git.file("a").readText()).isEqualTo("2")
				assertWithMessage(content).that(git.file(".git/ANDROIDIDE_SEQUENCE").exists()).isFalse()
			}
		}

	@Test
	fun `a file is replaced as a whole`() {
		val file = git.file(".git/state").apply { writeText("old and longer") }
		// Whoever has it open still reads the old one to its end
		file.reader().use { old ->
			writeWhole(file, "new")
			assertThat(old.readText()).isEqualTo("old and longer")
		}
		assertThat(file.readText()).isEqualTo("new")
		assertThat(file.parentFile!!.list()!!.filter { it.startsWith("state") }).containsExactly("state")
	}

	@Test
	fun `what is staged after a squashed merge was taken back is not of it`() =
		runTest {
			squashConflict()
			val markers = git.file("a").readText()
			for ((name, takeBack) in listOf<Pair<String, suspend () -> Unit>>(
				"reset" to { integration.reset("HEAD", ResetMode.HARD) },
				"rollback" to { git.repo.workTree.rollback(git.repo.getStatus().run { changes + conflicted }) },
				"git" to { git.run("reset", "--hard") },
			)) {
				if (git.repo.getStatus().state == GitOperationState.NONE) integration.merge("feature", MergeOptions(squash = true))
				assertWithMessage(name).that(git.file("a").readText()).isEqualTo(markers)
				takeBack()
				assertWithMessage(name).that(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)

				git.write("a", "new\n")
				// Not by this app
				Git.open(git.dir).use { it.add().addFilepattern("a").call() }

				assertWithMessage(name).that(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
				assertWithMessage(name).that(integration.abort()).isEqualTo(GitResult.UpToDate)
				assertWithMessage(name).that(git.file("a").readText()).isEqualTo("new\n")
				integration.reset("HEAD", ResetMode.HARD)
			}
		}

	@Test
	fun `nothing changes if the index or the branch is locked`() =
		runTest {
			git.commit("first", "a" to "1\n")
			val tip = git.commit("second", "a" to "2\n").hash

			for ((lock, action) in listOf(
				".git/index.lock" to suspend { integration.dropCommits(setOf(tip)) },
				".git/refs/heads/main.lock" to suspend { integration.dropCommits(setOf(tip)) },
				".git/refs/heads/main.lock" to suspend { integration.reword(tip, "other") },
			)) {
				git.write(lock, "")
				val failure = runCatching { action() }.exceptionOrNull()
				git.file(lock).delete()
				assertThat(failure).isInstanceOf(GitException.Locked::class.java)
				assertThat(git.subjects()).containsExactly("second", "first").inOrder()
				assertThat(git.paths()).isEmpty()
			}
			integration.dropCommits(setOf(tip))
			assertThat(git.file("a").readText()).isEqualTo("1\n")
		}

	@Test
	fun `a merge and a reset wait for what changes files`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "a" to "2\n")
			git.repo.branches.checkout("main")
			git.repo.remotes.add("origin", git.dir.toURI().toString())

			JGitRepository(git.dir).use { other ->
				git.repo.stashes.around {
					for (action in listOf(
						suspend { other.integration.merge("feature").let {} },
						suspend { other.integration.reset("feature", ResetMode.HARD) },
						suspend { other.remotes.pull(PullRequest("origin", "feature")).let {} },
					)) {
						assertThat(withContext(Dispatchers.Default) { withTimeoutOrNull(200) { action() } }).isNull()
					}
					GitResult.Done
				}
			}

			assertThat(git.subjects()).containsExactly("first")
			assertThat(git.file("a").readText()).isEqualTo("1\n")
		}

	/** Picks "fine", "theirs" and "last", of which the second conflicts. Returns the commit before them. */
	private suspend fun stoppedPicks(): String {
		git.commit("first", "a" to "1\n", "b" to "1\n")
		git.repo.branches.create("feature")
		val picks = listOf(git.commit("fine", "b" to "2\n"), git.commit("theirs", "a" to "2\n"), git.commit("last", "c" to "1\n"))
		git.repo.branches.checkout("main")
		val start = git.commit("ours", "a" to "3\n").hash
		assertThat(integration.cherryPick(picks.map { it.hash })).isEqualTo(GitResult.Conflicts(listOf("a")))
		assertThat(git.subjects().first()).isEqualTo("fine")
		return start
	}

	@Test
	fun `aborting a cherry-pick takes back those that were picked before the one with conflicts`() =
		runTest {
			val start = stoppedPicks()
			git.write("mine", "not tracked\n")

			// It can be aborted again after a failure
			val lock = git.file(".git/refs/heads/main.lock").apply { createNewFile() }
			assertThat(runCatching { integration.abort() }.isFailure).isTrue()
			lock.delete()
			assertThat(integration.abort()).isEqualTo(GitResult.Done)

			assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(start)
			assertThat(listOf("a", "b", "mine").map { git.file(it).readText() }).containsExactly("3\n", "1\n", "not tracked\n").inOrder()
			assertThat(git.paths()).containsExactly("mine", "UNTRACKED")
		}

	@Test
	fun `commits do not wait for one that was aborted elsewhere`() =
		runTest {
			stoppedPicks()
			git.run("cherry-pick", "--abort")
			git.run("-c", "user.name=Other", "-c", "user.email=o@e", "-c", "commit.gpgsign=false", "commit", "--allow-empty", "-m", "unrelated")
			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
			assertThat(git.subjects().first()).isEqualTo("unrelated")

			// On the same commit as the one that stopped
			git.run("reset", "--hard", "HEAD~1")
			stopAgain()
			val head = git.repo.history.commit("HEAD").hash
			git.run("cherry-pick", "--quit")
			git.run("reset", "--hard", head)
			git.run("-c", "user.name=Other", "-c", "user.email=o@e", "-c", "commit.gpgsign=false", "commit", "--allow-empty", "-m", "unrelated")
			assertThat(integration.continueOperation()).isEqualTo(GitResult.UpToDate)
			assertThat(git.subjects().first()).isEqualTo("unrelated")
		}

	private suspend fun stopAgain() {
		val picks = git.repo.history.commitsBetween("HEAD", "feature").map { it.hash }.reversed()
		assertThat(integration.cherryPick(picks)).isInstanceOf(GitResult.Conflicts::class.java)
	}

	@Test
	fun `aborting leaves what is staged in a file that both sides changed in the same way`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "2\n", "b" to "same\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "3\n", "b" to "same\n")
			for (start in listOf<suspend () -> GitResult>({ integration.merge("feature") }, { integration.cherryPick(listOf("feature")) })) {
				assertThat(start()).isEqualTo(GitResult.Conflicts(listOf("a")))
				git.write("b", "mine\n")
				git.repo.workTree.add(listOf("b"))
				assertThat(integration.abort()).isEqualTo(GitResult.Done)
				assertThat(listOf("a", "b").map { git.file(it).readText() }).containsExactly("3\n", "mine\n").inOrder()
				integration.reset("HEAD", ResetMode.HARD)
			}
		}

	@Test
	fun `a squashed merge that was taken back is over also if the log of HEAD was emptied before and after that`() =
		runTest {
			squashConflict(emptiesLog = true)
			// Without conflicts, the log is all that tells
			git.repo.workTree.resolve("a", "4\n")
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
			git.run("reset", "--hard")
			git.run("reflog", "expire", "--expire=now", "--all")
			git.write("a", "new\n")
			git.run("add", "a")
			assertThat(integration.abort()).isEqualTo(GitResult.UpToDate)
			assertThat(git.file("a").readText()).isEqualTo("new\n")
		}

	@Test
	fun `a squashed merge that was taken back elsewhere is over without a log of HEAD too`() =
		runTest {
			git.run("config", "core.logAllRefUpdates", "false")
			git.file(".git/logs").deleteRecursively()
			squashConflict()
			git.run("reset", "--hard")
			git.write("a", "new\n")
			git.run("add", "a")
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.NONE)
			assertThat(integration.abort()).isEqualTo(GitResult.UpToDate)
			assertThat(git.file("a").readText()).isEqualTo("new\n")
		}
}
