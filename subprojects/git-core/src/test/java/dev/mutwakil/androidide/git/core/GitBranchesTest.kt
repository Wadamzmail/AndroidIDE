package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.lib.Repository
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Paths

class GitBranchesTest {
	@get:Rule
	val git = GitTestRepository()

	private suspend fun names() = git.repo.branches.list().map { it.name }

	/** Makes the remote branch `origin/name` at the commit [hash]. */
	private fun remoteBranch(
		name: String,
		hash: String,
	) {
		val config = git.file(".git/config")
		if ("remote" !in config.readText()) {
			config.appendText("[remote \"origin\"]\n\turl = nowhere\n\tfetch = +refs/heads/*:refs/remotes/origin/*\n")
		}
		git.write(".git/refs/remotes/origin/$name", hash + "\n")
	}

	@Test
	fun `only the default branch of a remote is left out of the list`() =
		runTest {
			val hash = git.commit("first", "a" to "1").hash
			git.repo.branches.create("feature/HEAD", checkout = false)
			remoteBranch("main", hash)
			remoteBranch("HEAD", hash)

			assertThat(names()).containsExactly("main", "feature/HEAD", "origin/main")
		}

	@Test
	fun `a new branch is not left behind if it could not be checked out`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.create("other")
			git.commit("second", "a" to "22", "new" to "1")
			git.repo.branches.checkout("main")
			git.write("new", "mine")

			for (mode in listOf(CheckoutMode.SAFE, CheckoutMode.SMART)) {
				assertThat(git.repo.branches.create("feature", "other", mode = mode)).isEqualTo(GitResult.LocalChanges(listOf("new")))
				assertThat(names()).containsExactly("main", "other")
			}
			assertThat(git.repo.branches.create("feature", "other", mode = CheckoutMode.FORCE)).isEqualTo(GitResult.Done)
			assertThat(git.repo.branches.current()?.name).isEqualTo("feature")

			assertThrows(Exception::class.java) { runBlocking { git.repo.branches.create("other") } }
			assertThat(names()).contains("other")
		}

	@Test
	fun `a file can come in place of a directory with changes, and all that would be lost is told before`() =
		runTest {
			git.commit("first", "dir" to "file")
			git.repo.branches.create("file")
			git.repo.branches.checkout("main")
			git.commit("second", "dir" to null)
			git.commit("third", "dir/a" to "1", "dir/b/c" to "1", "dir/clean" to "1", "dir/script" to "1", ".gitignore" to "*.log")
			git.write("dir/a", "mine")
			git.write("dir/new", "mine")
			git.write("dir/b/x.log", "mine")
			git.file("dir/script").setExecutable(true)
			val before = listOf("dir/a", "dir/b/x.log", "dir/new", "dir/script")

			for (mode in listOf(CheckoutMode.SAFE, CheckoutMode.FORCE)) {
				val result = git.repo.branches.checkout("file", mode, listOf("dir/a"))
				assertThat((result as GitResult.LocalChanges).paths).containsExactlyElementsIn(before)
				for (path in before - "dir/script") assertThat(git.file(path).readText()).isEqualTo("mine")
			}
			assertThat(git.repo.branches.checkout("file", CheckoutMode.FORCE, before)).isEqualTo(GitResult.Done)
			assertThat(git.file("dir").readText()).isEqualTo("file")
			assertThat(git.repo.getStatus().isClean).isTrue()
		}

	@Test
	fun `no file is touched if they cannot all be kept first`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write("a", "mine")
			val before = Files.readAttributes(git.file("a").toPath(), BasicFileAttributes::class.java).fileKey()

			// The second copy finds the first
			assertThrows(FileAlreadyExistsException::class.java) { git.repo.branches.withoutChangesOf(listOf("a", "a")) { error("not reached") } }

			assertThat(git.file("a").readText()).isEqualTo("mine")
			assertThat(Files.readAttributes(git.file("a").toPath(), BasicFileAttributes::class.java).fileKey()).isEqualTo(before)
			assertThat(git.file(".git").list()!!.filter { it.startsWith("checkout-backup") }).isEmpty()
		}

	@Test
	fun `discarded changes come back if what they were discarded for fails`() =
		runTest {
			git.commit("first", "a" to "1", "gone" to "1", "index" to "1")
			git.write("a", "mine")
			git.write("index", "mine")
			git.write("new/b", "mine")
			git.repo.workTree.stage(listOf("a", "new/b"))
			git.file("gone").delete()

			val paths = listOf("a", "new/b", "gone", "index")
			assertThrows(IllegalStateException::class.java) {
				git.repo.branches.withoutChangesOf(paths) {
					assertThat(git.file("a").readText()).isEqualTo("1")
					assertThat(git.file("new/b").exists()).isFalse()
					error("moved")
				}
			}

			assertThat(git.file("a").readText()).isEqualTo("mine")
			assertThat(git.file("new/b").readText()).isEqualTo("mine")
			assertThat(git.file("index").readText()).isEqualTo("mine")
			assertThat(git.file("gone").exists()).isFalse()
			assertThat(git.staged("a")).isEqualTo("mine")
			assertThat(git.staged("new/b")).isEqualTo("mine")

			// What is written meanwhile is not lost for it
			val error = assertThrows(GitException.NotRestored::class.java) {
				git.repo.branches.withoutChangesOf(paths) {
					git.write("a", "written meanwhile")
					error("moved")
				}
			}
			assertThat(git.file("a").readText()).isEqualTo("written meanwhile")
			val backup = git.file(".git").listFiles()!!.single { "backup" in it.name }
			assertThat(error).hasMessageThat().contains(backup.path)
			assertThat(File(backup, "files/a").readText()).isEqualTo("mine")
			backup.deleteRecursively()

			// The index cannot be written if another git has it
			val locked = git.file(".git/index.lock")
			assertThrows(GitException.NotRestored::class.java) {
				git.repo.branches.withoutChangesOf(paths) {
					locked.createNewFile()
					error("moved")
				}
			}
			locked.delete()
			val other = git.file(".git").listFiles()!!.single { "backup" in it.name }
			assertThat(File(other, "index").length()).isGreaterThan(0)
			other.deleteRecursively()

			git.repo.branches.withoutChangesOf(paths) {}
			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(git.file(".git").list()!!.filter { "backup" in it }).isEmpty()
		}

	@Test
	fun `what others staged while changes were discarded stays`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1", "dir/c" to "1")
			git.write("a", "mine")
			git.repo.workTree.stage(listOf("a"))

			assertThrows(IllegalStateException::class.java) {
				git.repo.branches.withoutChangesOf(listOf("a")) {
					git.write("b", "theirs")
					git.write("dir/new", "theirs")
					git.run("add", "b", "dir/new")
					error("moved")
				}
			}

			assertThat(git.staged("a")).isEqualTo("mine")
			assertThat(git.file("a").readText()).isEqualTo("mine")
			for (path in listOf("b", "dir/new")) assertThat(git.staged(path)).isEqualTo("theirs")
			assertThat(git.staged("dir/c")).isEqualTo("1")
			assertThat(git.file(".git").list()!!.filter { "backup" in it }).isEmpty()
		}

	@Test
	fun `a file is not staged next to a directory of its name that others staged meanwhile`() =
		runTest {
			git.commit("first", "b" to "1")
			git.write("a", "mine")
			git.repo.workTree.stage(listOf("a"))

			assertThrows(GitException.NotRestored::class.java) {
				git.repo.branches.withoutChangesOf(listOf("a")) {
					git.write("a/x", "theirs")
					git.run("add", "a/x")
					error("moved")
				}
			}

			val index = org.eclipse.jgit.api.Git.open(git.dir).use { it.repository.readDirCache() }
			assertThat((0 until index.entryCount).map { index.getEntry(it).pathString }).containsExactly("a/x", "b")
		}

	@Test
	fun `files that others wrote while changes were discarded are never lost`() =
		runTest {
			git.commit("first", "a" to "1", "gone" to "1")
			git.write("a", "mine")
			git.file("gone").delete()

			val error =
				assertThrows(GitException.NotRestored::class.java) {
					git.repo.branches.withoutChangesOf(listOf("a", "gone")) {
						git.write("a", "written meanwhile")
						git.write("gone", "written meanwhile")
						error("moved")
					}
				}

			for (path in listOf("a", "gone")) assertThat(git.file(path).readText()).isEqualTo("written meanwhile")
			assertThat(File(error.backup, "files/a").readText()).isEqualTo("mine")
		}

	@Test
	fun `a file that is written right after changes were discarded is not taken for the discarded one`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write("a", "mine")
			var isWritten = false
			val listener =
				Repository.getGlobalListenerList().addIndexChangedListener {
					if (!isWritten && git.file("a").readText() == "1") {
						isWritten = true
						git.write("a", "written meanwhile")
					}
				}

			val failure = runCatching { git.repo.branches.withoutChangesOf(listOf("a")) { error("moved") } }.exceptionOrNull()
			listener.remove()

			assertThat(isWritten).isTrue()
			assertThat(git.file("a").readText()).isEqualTo("written meanwhile")
			assertThat(failure).isInstanceOf(GitException.NotRestored::class.java)
			assertThat(File((failure as GitException.NotRestored).backup, "files/a").readText()).isEqualTo("mine")
		}

	@Test
	fun `discarded changes come back also if git converts line ends`() =
		runTest {
			git.run("config", "core.autocrlf", "true")
			git.commit("first", "a" to "1\r\n2\r\n")
			git.write("a", "mine\r\n")

			assertThrows(IllegalStateException::class.java) { git.repo.branches.withoutChangesOf(listOf("a")) { error("moved") } }

			assertThat(git.file("a").readText()).isEqualTo("mine\r\n")
		}

	@Test
	fun `a file is only put where nothing is`() =
		runTest {
			git.write("from", "mine")
			git.file("from").setExecutable(true)
			Files.createSymbolicLink(git.file("link").toPath(), Paths.get("from"))
			git.write("taken", "written meanwhile")
			Files.createSymbolicLink(git.file("dangling").toPath(), Paths.get("nowhere"))

			for (from in listOf("from", "link")) {
				for (to in listOf("taken", "dangling")) {
					assertThrows(FileAlreadyExistsException::class.java) { git.repo.branches.putNew(git.file(from), git.file(to)) }
				}
			}
			assertThat(git.file("taken").readText()).isEqualTo("written meanwhile")
			assertThat(git.file("nowhere").exists()).isFalse()

			git.repo.branches.putNew(git.file("from"), git.file("new/file"))
			assertThat(git.file("new/file").readText()).isEqualTo("mine")
			assertThat(git.file("new/file").canExecute()).isTrue()
		}

	@Test
	fun `links come back as links`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1")
			git.run("rm", "-q", "a")
			Files.createSymbolicLink(git.file("a").toPath(), Paths.get("b"))
			git.run("add", "a")

			assertThrows(IllegalStateException::class.java) { git.repo.branches.withoutChangesOf(listOf("a")) { error("moved") } }

			assertThat(Files.readSymbolicLink(git.file("a").toPath()).toString()).isEqualTo("b")
			assertThat(git.file("b").readText()).isEqualTo("1")
		}

	@Test
	fun `a file that cannot be deleted again is told`() =
		runTest {
			git.commit("first", "dir/gone" to "1", "dir/other" to "1")
			git.file("dir/gone").delete()
			val dir = git.file("dir")
			dir.setWritable(false)
			val isProtected = !dir.canWrite()
			dir.setWritable(true)
			assumeTrue("Root can write everywhere", isProtected)

			val error =
				assertThrows(GitException.NotRestored::class.java) {
					git.repo.branches.withoutChangesOf(listOf("dir/gone")) {
						dir.setWritable(false)
						error("moved")
					}
				}
			dir.setWritable(true)

			assertThat(error.backup.isDirectory).isTrue()
			assertThat(git.file("dir/gone").exists()).isTrue()
		}

	@Test
	fun `a whole hash is a commit and not a branch called like it`() =
		runTest {
			val first = git.commit("first", "a" to "1")
			git.commit("second", "a" to "2")
			git.repo.branches.create(first.hash, checkout = false)

			git.repo.branches.checkout(first.hash)
			assertThat(git.file("a").readText()).isEqualTo("1")
			git.repo.branches.checkout(git.repo.branches.list().first { it.name == first.hash }.revision)
			assertThat(git.repo.branches.current()?.name).isEqualTo(first.hash)
			assertThat(git.file("a").readText()).isEqualTo("2")

			git.repo.branches.create(first.hash.uppercase(), "main", checkout = false)
			git.repo.branches.checkout(first.hash)
			assertThat(git.repo.branches.current()).isNull()
			assertThat(git.file("a").readText()).isEqualTo("1")
			git.repo.branches.create("from-hash", first.hash, checkout = false)
			assertThat(git.repo.history.commit("from-hash").hash).isEqualTo(first.hash)
		}

	@Test
	fun `a branch can be checked out by its full name`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.create("feature", checkout = false)

			git.repo.branches.checkout("refs/heads/feature")

			assertThat(git.repo.branches.current()?.name).isEqualTo("feature")
		}

	@Test
	fun `a remote branch is checked out as the branch that tracks it, or as a new one`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.create("feature", checkout = false)
			remoteBranch("feature", git.commit("second", "a" to "22").hash)

			git.repo.branches.checkout("origin/feature")
			assertThat(git.repo.branches.current()?.name).isEqualTo("origin-feature")
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/feature")
			assertThat(git.file("a").readText()).isEqualTo("22")

			git.repo.branches.checkout("main")
			git.repo.branches.rename("origin-feature", "mine")
			git.repo.branches.checkout("refs/remotes/origin/feature")
			assertThat(git.repo.branches.current()?.name).isEqualTo("mine")
		}

	@Test
	fun `a branch is merged if another one has its commits`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.create("feature")
			val hash = git.commit("second", "a" to "22").hash
			assertThat(git.repo.branches.isMerged("feature")).isFalse()
			assertThat(git.repo.branches.isMerged("main")).isTrue()

			git.repo.branches.create("copy", checkout = false)
			assertThat(git.repo.branches.isMerged("feature")).isTrue()
			git.repo.branches.delete("copy")
			remoteBranch("feature", hash)
			assertThat(git.repo.branches.isMerged("feature")).isTrue()
		}

	@Test
	fun `another branch is not checked out while a merge is not finished`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "22")
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "333")
			git.merge("feature")
			git.repo.workTree.resolve("a", "4444")
			git.write("b", "local")

			for (mode in listOf(CheckoutMode.SAFE, CheckoutMode.SMART)) {
				val failures =
					listOf(
						runCatching { git.repo.branches.checkout("feature", mode) },
						runCatching { git.repo.branches.create("new", mode = mode) },
					)
				for (failure in failures) assertThat(failure.exceptionOrNull()).isInstanceOf(GitException.OperationUnfinished::class.java)
			}
			assertThat(git.repo.workTree.state()).isEqualTo(GitOperationState.MERGING)
			assertThat(git.repo.stashes.list()).isEmpty()
			assertThat(git.file("b").readText()).isEqualTo("local")
		}

	@Test
	fun `a branch is checked out even if a tag has its name`() =
		runTest {
			git.commit("first", "a" to "1")
			for (name in listOf("feature", "new")) git.repo.branches.createTag(name, "HEAD")
			git.repo.branches.create("other")
			git.commit("second", "a" to "22")
			git.repo.branches.create("feature", checkout = false)

			for ((name, open) in listOf<Pair<String, suspend () -> Unit>>(
				"main" to { git.repo.branches.checkout("main") },
				"feature" to { git.repo.branches.checkout("feature") },
				"new" to { git.repo.branches.create("new", "feature") },
			)) {
				open()
				assertThat(git.repo.branches.current()?.name).isEqualTo(name)
			}
			assertThat(git.file("a").readText()).isEqualTo("22")
			assertThat(git.repo.branches.recent()).containsExactly("feature", "main", "other").inOrder()
		}

	@Test
	fun `a new branch starts at the remote branch and not at a tag with its name`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.createTag("origin/feature", "HEAD")
			remoteBranch("feature", git.commit("second", "a" to "22").hash)

			git.repo.branches.create("new", "origin/feature")
			assertThat(git.file("a").readText()).isEqualTo("22")
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/feature")
			git.repo.branches.create("old", "refs/tags/origin/feature")
			assertThat(git.file("a").readText()).isEqualTo("1")
		}

	@Test
	fun `a remote branch gets another name if a directory of branches has its own`() =
		runTest {
			val hash = git.commit("first", "a" to "1").hash
			git.repo.branches.create("feature/sub", checkout = false)
			git.repo.branches.create("topic", checkout = false)
			remoteBranch("feature", hash)
			remoteBranch("topic/sub", hash)

			git.repo.branches.checkout("origin/feature")
			assertThat(git.repo.branches.current()?.name).isEqualTo("origin-feature")
			git.repo.branches.checkout("origin/topic/sub")
			assertThat(git.repo.branches.current()?.name).isEqualTo("origin-topic-sub")
		}

	@Test
	fun `a tag with the name of a branch is neither renamed nor deleted, nor taken for it`() =
		runTest {
			git.commit("first", "a" to "1")
			for (name in listOf("feature", "new")) git.repo.branches.createTag(name, "HEAD")
			git.repo.branches.create("other")
			val hash = git.commit("second", "new" to "1").hash
			git.repo.branches.create("feature", checkout = false)
			assertThat(git.repo.history.commit("feature").hash).isEqualTo(hash)

			git.repo.branches.rename("feature", "renamed")
			git.repo.branches.rename("renamed", "feature")
			git.repo.branches.delete("feature")
			git.repo.branches.checkout("main")
			git.write("new", "mine")
			assertThat(git.repo.branches.create("new", "other")).isEqualTo(GitResult.LocalChanges(listOf("new")))

			assertThat(names()).containsExactly("main", "other")
			assertThat(git.repo.branches.tags().map { it.name }).containsExactly("feature", "new")
		}
}
