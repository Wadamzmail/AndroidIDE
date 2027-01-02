package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitVersion
import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.api.Git
import org.junit.Rule
import org.junit.Test

class GitStashesTest {
	@get:Rule
	val git = GitTestRepository()

	@Test
	fun `a stash tells whether it conflicts or was refused`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.write("a", "stashed\n")
			git.repo.stashes.create()

			git.write("a", "local\n")
			assertThat(git.repo.stashes.apply(git.repo.stashes.list().first().hash, drop = true)).isEqualTo(GitResult.LocalChanges(emptyList()))
			assertThat(git.file("a").readText()).isEqualTo("local\n")

			git.commit("second", "a" to "other\n")
			assertThat(git.repo.stashes.apply(git.repo.stashes.list().first().hash, drop = true)).isEqualTo(GitResult.Conflicts(listOf("a")))
			assertThat(git.repo.stashes.list()).hasSize(1)
		}

	@Test
	fun `the files of a stash that were not tracked are among its changes`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "22\n")
			git.write("dir/new", "new\n")
			git.repo.stashes.create(includeUntracked = true)

			val stash = git.repo.stashes.list().single()
			val changes = git.repo.stashes.changes(stash)

			assertThat(changes.map { it.path to it.type }).containsExactly("a" to ChangeType.MODIFIED, "dir/new" to ChangeType.ADDED)
			assertThat(git.repo.history.content("dir/new", GitVersion.Stash(stash.hash))?.decodeToString()).isEqualTo("new\n")
			val patch = git.repo.history.patch(git.repo.history.parentOf(stash.hash), GitVersion.Stash(stash.hash)).decodeToString()
			assertThat(patch).contains("+++ b/a")
			assertThat(patch).contains("+++ b/dir/new")
			val some = git.repo.history.patch(git.repo.history.parentOf(stash.hash), GitVersion.Stash(stash.hash), listOf("a"))
			assertThat(some.decodeToString()).doesNotContain("dir/new")
			val version = GitVersion.Stash(stash.hash)
			assertThat(git.repo.history.changes(version, version)).isEmpty()
			assertThat(git.repo.history.patch(version, version)).isEmpty()
			assertThat(git.repo.history.changes(version, GitVersion.Empty).map { it.path to it.type })
				.containsExactly("a" to ChangeType.DELETED, "dir/new" to ChangeType.DELETED)
			assertThat(git.repo.history.content("a", GitVersion.Stash(stash.hash))?.decodeToString()).isEqualTo("22\n")
		}

	@Test
	fun `what is staged is staged again after a smart checkout`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "b" to "22\n")
			git.write("a", "staged\n")
			git.repo.workTree.add(listOf("a"))
			git.write("a", "on disk\n")

			assertThat(git.repo.branches.checkout("main", CheckoutMode.SMART)).isEqualTo(GitResult.Done)

			assertThat(git.file("a").readText()).isEqualTo("on disk\n")
			assertThat(git.staged("a")).isEqualTo("staged\n")
			assertThat(git.repo.stashes.list()).isEmpty()
		}

	@Test
	fun `a changed submodule does not take an older stash for the one of a checkout`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "older\n")
			git.repo.stashes.create("older")
			Git.init().setDirectory(git.file("sub")).call().use { sub ->
				sub.commit().setMessage("one").setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call()
				git.repo.workTree.commit(CommitRequest("submodule", listOf("sub"), author = GitTestRepository.AUTHOR))
				git.repo.branches.create("feature", checkout = false)
				sub.commit().setMessage("two").setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call()
			}

			assertThat(git.repo.branches.checkout("feature", CheckoutMode.SMART)).isEqualTo(GitResult.Done)

			assertThat(git.repo.stashes.list().map { it.message }.single()).contains("older")
			assertThat(git.file("a").readText()).isEqualTo("1\n")
		}

	@Test
	fun `the message of a stash is kept as it is`() =
		runTest {
			git.commit("first", "a" to "1\n")
			val messages = listOf("{}", "it's {0} '{'", "it's", "plain")
			for (message in messages) {
				git.write("a", "$message\n")
				git.repo.stashes.create(message)
			}
			assertThat(git.repo.stashes.list().map { it.message.substringAfter(": ") }).isEqualTo(messages.reversed())
		}

	@Test
	fun `dropping an older stash changes the fingerprint`() =
		runTest {
			git.commit("first", "a" to "1\n")
			for (text in listOf("one", "three")) {
				git.write("a", text)
				git.repo.stashes.create()
			}
			val before = git.repo.history.fingerprint()

			git.repo.stashes.drop(git.repo.stashes.list()[1].hash)

			assertThat(git.repo.history.fingerprint()).isNotEqualTo(before)
		}

	@Test
	fun `of a stash that is stored twice the chosen one is dropped`() =
		runTest {
			git.commit("first", "a" to "1\n")
			for (text in listOf("one", "two")) {
				git.write("a", text)
				git.repo.stashes.create(text)
			}
			val (two, one) = git.repo.stashes.list().map { it.hash }
			val log = git.file(".git/logs/refs/stash")

			// What git stash store does
			fun store(
				hash: String,
				second: Long,
			) {
				val last = log.readLines().last { it.isNotEmpty() }.split(" ")[1]
				log.appendText("$last $hash Tester <tester@example.com> $second +0000\tagain\n")
				git.write(".git/refs/stash", "$hash\n")
			}
			store(one, 2_000_000_000)
			val (newer, other, older) = git.repo.stashes.list()
			assertThat(listOf(newer, other, older).map { it.hash }).containsExactly(one, two, one).inOrder()
			assertThat(setOf(newer.key, other.key, older.key)).hasSize(3)

			git.repo.stashes.drop(older)
			assertThat(git.repo.stashes.list().map { it.key }).containsExactly(newer.key, other.key).inOrder()
			// Stored again at once, so there are as many as before
			store(one, 2_000_000_001)
			assertThat(git.repo.stashes.list().map { it.key }).doesNotContain(older.key)
			assertThat(runCatching { git.repo.stashes.drop(older) }.isFailure).isTrue()
			assertThat(runCatching { git.repo.stashes.apply(older, drop = true) }.isFailure).isTrue()
			assertThat(git.repo.stashes.list()).hasSize(3)
			assertThat(git.file("a").readText()).isEqualTo("1\n")

			// Within the same second
			store(one, 2_000_000_001)
			val (last, first) = git.repo.stashes.list()
			assertThat(last.key).isNotEqualTo(first.key)
			git.repo.stashes.drop(first)
			assertThat(runCatching { git.repo.stashes.drop(last) }.isFailure).isTrue()
			assertThat(git.repo.stashes.apply(newer, drop = true)).isEqualTo(GitResult.Done)
			assertThat(git.repo.stashes.list().map { it.hash }).containsExactly(one, two).inOrder()
		}

	@Test
	fun `a stash is found by its hash whatever its number is now`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.write("a", "older\n")
			git.repo.stashes.create("older")
			val older = git.repo.stashes.list().single()
			git.write("b", "newer\n")
			git.repo.stashes.create("newer")

			assertThat(git.repo.stashes.apply(older.hash, drop = true)).isEqualTo(GitResult.Done)

			assertThat(git.file("a").readText()).isEqualTo("older\n")
			assertThat(git.repo.stashes.list().single().message).contains("newer")
			assertThat(runCatching { git.repo.stashes.drop(older.hash) }.isFailure).isTrue()
			assertThat(git.repo.stashes.list()).hasSize(1)
		}

	@Test
	fun `changes that conflict after a smart checkout stay in the stash that the result names`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "a" to "other\n")
			git.repo.branches.checkout("main")
			git.write("a", "local\n")

			val result = git.repo.branches.checkout("feature", CheckoutMode.SMART) as GitResult.StashNotRestored

			assertThat(result.outcome).isEqualTo(GitResult.Done)
			assertThat(git.repo.stashes.list().map { it.hash }).containsExactly(result.hash)
			assertThat(git.repo.branches.current()?.name).isEqualTo("feature")
		}

	@Test
	fun `a stash is refused while something else is staged, which stays so`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.write("a", "stashed\n")
			git.repo.stashes.create()
			git.write("b", "staged\n")
			git.write("new", "staged\n")
			git.repo.workTree.add(listOf("b", "new"))

			assertThat(git.repo.stashes.apply(git.repo.stashes.list().single().hash)).isEqualTo(GitResult.LocalChanges(emptyList()))

			assertThat(git.file("a").readText()).isEqualTo("1\n")
			assertThat(listOf("b", "new").map { git.staged(it) }).containsExactly("staged\n", "staged\n")
		}

	@Test
	fun `a stash restores nothing if one of its files is in the way`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "stashed\n")
			git.write("new", "stashed\n")
			git.repo.stashes.create(includeUntracked = true)
			git.write("new", "mine\n")

			val result = git.repo.stashes.apply(git.repo.stashes.list().single().hash, drop = true)

			assertThat(result).isEqualTo(GitResult.LocalChanges(listOf("new")))
			assertThat(git.file("a").readText()).isEqualTo("1\n")
			assertThat(git.file("new").readText()).isEqualTo("mine\n")
			assertThat(git.repo.stashes.list()).hasSize(1)
		}

	@Test
	fun `changes that a failed checkout could not restore are named, and known after a restart`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "a" to "other\n")
			git.repo.branches.checkout("main")
			git.write("a", "local\n")
			git.write(".git/HEAD.lock", "")

			val failure = runCatching { git.repo.branches.checkout("feature", CheckoutMode.SMART) }.exceptionOrNull() as GitException.StashLeft
			git.file(".git/HEAD.lock").delete()

			JGitRepository(git.dir).use { reopened ->
				assertThat(reopened.stashes.unrestored()?.hash).isEqualTo(failure.hash)
				reopened.stashes.forgetUnrestored(failure.hash)
				assertThat(reopened.stashes.unrestored()).isNull()
				assertThat(reopened.stashes.list().map { it.hash }).containsExactly(failure.hash)
			}
		}

	@Test
	fun `a stash that an operation will restore cannot be deleted meanwhile`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "older\n")
			git.repo.stashes.create("older")
			git.write("a", "local\n")

			JGitRepository(git.dir).use { other ->
				git.repo.stashes.around {
					val stash = other.stashes.list().first()
					for (delete in listOf(suspend { other.stashes.drop(stash.hash) }, suspend { other.stashes.apply(stash.hash).let {} }, suspend { other.stashes.create().let {} })) {
						assertThat(runCatching { delete() }.exceptionOrNull()).isInstanceOf(GitException.OperationUnfinished::class.java)
					}
					other.stashes.clear()
					assertThat(other.stashes.list().map { it.hash }).containsExactly(stash.hash)
					assertThat(other.stashes.unrestored()).isNull()
					GitResult.Done
				}
			}

			assertThat(git.file("a").readText()).isEqualTo("local\n")
			assertThat(git.repo.stashes.list()).isEmpty()
		}

	@Test
	fun `a stash does not replace files that are where it needs directories, or the other way round`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("dir/new", "stashed\n")
			git.write("file", "stashed\n")
			git.write("added/new", "stashed\n")
			git.repo.workTree.add(listOf("added/new"))
			git.repo.stashes.create(includeUntracked = true)
			// JGit leaves the empty directories
			for (name in listOf("dir", "added")) git.file(name).deleteRecursively()
			git.write("dir", "mine\n")
			git.write("added", "mine\n")
			git.write("file/new", "mine\n")

			val result = git.repo.stashes.apply(git.repo.stashes.list().single().hash, drop = true) as GitResult.LocalChanges

			assertThat(result.paths).containsExactly("dir", "added", "file/new")
			assertThat(listOf("dir", "added", "file/new").map { git.file(it).readText() }.distinct()).containsExactly("mine\n")
			assertThat(git.repo.stashes.list()).hasSize(1)
		}

	@Test
	fun `a stash can make a directory of a file, and a file of a directory`() =
		runTest {
			git.commit("first", "a" to "1\n", "dir/b" to "1\n")
			git.file("a").delete()
			git.write("a/new", "2\n")
			git.file("dir").deleteRecursively()
			git.write("dir", "2\n")
			git.repo.workTree.add(listOf("a", "a/new", "dir/b", "dir"))
			git.repo.stashes.create()
			assertThat(git.file("a").readText()).isEqualTo("1\n")

			assertThat(git.repo.stashes.apply(git.repo.stashes.list().single().hash, drop = true)).isEqualTo(GitResult.Done)

			assertThat(listOf("a/new", "dir").map { git.file(it).readText() }).containsExactly("2\n", "2\n")
		}

	@Test
	fun `a conflict that was resolved by an empty file stays so if the stash is applied again`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "stashed\n")
			git.repo.stashes.create()
			git.commit("second", "a" to "other\n")
			val hash = git.repo.stashes.list().single().hash
			assertThat(git.repo.stashes.apply(hash)).isEqualTo(GitResult.Conflicts(listOf("a")))
			git.write("a", "")

			assertThat(runCatching { git.repo.stashes.apply(hash) }.exceptionOrNull()).isInstanceOf(GitException.UnresolvedConflicts::class.java)

			assertThat(git.file("a").readText()).isEmpty()
		}

	@Test
	fun `changes that a checkout could not restore are known after a restart, with what was staged`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "a" to "other\n")
			val hashes = mutableListOf<String>()
			repeat(2) {
				git.repo.branches.checkout("main")
				git.write("a", "local $it\n")
				git.write("b", "staged\n")
				git.repo.workTree.add(listOf("b"))
				git.write("b", "on disk\n")
				hashes += (git.repo.branches.checkout("feature", CheckoutMode.SMART) as GitResult.StashNotRestored).hash
				git.repo.workTree.discardAll()
			}

			JGitRepository(git.dir).use { reopened ->
				assertThat(reopened.stashes.unrestored()?.hash).isEqualTo(hashes[1])
				reopened.stashes.forgetUnrestored(hashes[1])
				assertThat(reopened.stashes.unrestored()?.hash).isEqualTo(hashes[0])
				reopened.branches.checkout("main")

				assertThat(reopened.stashes.apply(hashes[0], drop = true)).isEqualTo(GitResult.Done)

				assertThat(git.file("b").readText()).isEqualTo("on disk\n")
				assertThat(git.staged("b")).isEqualTo("staged\n")
				assertThat(reopened.stashes.unrestored()).isNull()
				assertThat(reopened.stashes.list().map { it.hash }).containsExactly(hashes[1])
			}
		}

	@Test
	fun `a stash of an operation stays if what was staged conflicts, and gives back the files`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n")
			git.repo.branches.create("feature")
			git.commit("second", "a" to "2\n")
			git.repo.branches.checkout("main")
			git.write("a", "3\n")
			git.repo.workTree.add(listOf("a"))
			git.write("a", "2\n")
			git.write("b", "local\n")

			val result = git.repo.branches.checkout("feature", CheckoutMode.SMART) as GitResult.StashNotRestored
			assertThat(git.paths()).isEmpty()

			assertThat(git.repo.stashes.apply(result.hash, drop = true)).isInstanceOf(GitResult.StashNotRestored::class.java)
			assertThat(git.file("b").readText()).isEqualTo("local\n")
			assertThat(git.repo.stashes.list().map { it.hash }).containsExactly(result.hash)
		}

	@Test
	fun `a file that replaced a directory comes back with what was staged of it`() =
		runTest {
			git.commit("first", "a" to "1\n", "dir/b" to "1\n")
			git.repo.branches.create("feature", checkout = false)
			git.file("dir").deleteRecursively()
			git.write("dir", "staged\n")
			git.repo.workTree.add(listOf("dir/b", "dir"))
			git.write("dir", "on disk\n")

			assertThat(git.repo.branches.checkout("feature", CheckoutMode.SMART)).isEqualTo(GitResult.Done)

			assertThat(git.file("dir").readText()).isEqualTo("on disk\n")
			assertThat(git.staged("dir")).isEqualTo("staged\n")
			assertThat(git.repo.stashes.list()).isEmpty()
		}

	@Test
	fun `a stash is known if the app was closed before its hash was written`() =
		runTest {
			val message = "Uncommitted changes before an operation"
			val pending = git.file(".git/ANDROIDIDE_AUTOSTASH")

			suspend fun stash(
				text: String,
				message: String,
			): String {
				git.write("a", text)
				git.repo.stashes.create(message)
				return git.repo.stashes
					.list()
					.first()
					.hash
			}
			git.commit("first", "a" to "1\n")
			pending.writeText("left after:\n")
			assertThat(git.repo.stashes.unrestored()).isNull()
			assertThat(pending.exists()).isFalse()

			// Closed before the stash was made: the older one is not taken for it
			val older = stash("older\n", message)
			pending.writeText("left after:$older\n")
			assertThat(git.repo.stashes.unrestored()).isNull()

			// Closed after it, and the user made another one since
			val lost = stash("lost\n", message)
			stash("mine\n", "mine")
			pending.writeText("left after:$older\n")
			assertThat(git.repo.stashes.unrestored()?.hash).isEqualTo(lost)
			git.repo.stashes.forgetUnrestored(lost)
			assertThat(git.repo.stashes.unrestored()).isNull()
		}

	@Test
	fun `a merge whose conflicts are resolved is not offered to be aborted by the old tab`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "2\n")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "3\n")
			git.merge("feature")
			assertThat(git.repo.getStatus().isMerging).isTrue()

			git.repo.workTree.resolve("a", "4\n")

			assertThat(git.repo.getStatus().isMerging).isFalse()
			assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
		}

	@Test
	fun `an operation is done also if its stash cannot be restored as the index is locked`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "2\n")
			val lock = git.file(".git/index.lock")

			val result =
				git.repo.stashes.around {
					lock.writeText("")
					GitResult.Done
				}

			assertThat((result as GitResult.StashNotRestored).outcome).isEqualTo(GitResult.Done)
			assertThat(git.repo.stashes.unrestored()!!.hash).isEqualTo(result.hash)
			lock.delete()
			assertThat(git.repo.stashes.apply(result.hash, drop = true)).isEqualTo(GitResult.Done)
			assertThat(git.file("a").readText()).isEqualTo("2\n")
		}
}
