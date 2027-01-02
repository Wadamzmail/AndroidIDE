package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.DiffLine
import dev.mutwakil.androidide.git.core.models.GitRef
import dev.mutwakil.androidide.git.core.models.GitRefKind
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogEntry
import dev.mutwakil.androidide.git.core.models.LogQuery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.api.Git
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import kotlin.coroutines.CoroutineContext

class GitHistoryTest {
	@get:Rule
	val git = GitTestRepository()

	private suspend fun log(query: LogQuery = LogQuery()): List<LogEntry> = git.repo.history.openLog(query).use { it.next(100) }

	@Test
	fun `another git that went to a branch and back is noticed`() =
		runTest {
			git.commit("first", "a" to "1")
			git.repo.branches.create("other", checkout = false)
			val before = git.repo.history.fingerprint()
			git.run("checkout", "-q", "other")
			git.run("checkout", "-q", "main")
			assertThat(git.repo.history.fingerprint()).isNotEqualTo(before)
		}

	@Test
	fun `a repository without commits has an empty log`() =
		runTest {
			git.repo.history.openLog(LogQuery()).use { log ->
				assertThat(log.next(10)).isEmpty()
				assertThat(log.isAtEnd).isTrue()
			}
			assertThat(git.repo.history.recentMessages()).isEmpty()
			assertThat(git.repo.branches.list()).isEmpty()
		}

	@Test
	fun `the log shows all branches with their refs and lanes`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("feature", "b" to "1")
			git.repo.branches.checkout("main")
			git.commit("main", "a" to "2")
			git.merge("feature")
			git.repo.branches.createTag("v1", "HEAD")

			val entries = log()

			assertThat(entries).hasSize(4)
			assertThat(entries.first().refs).containsExactly(
				GitRef("HEAD", GitRefKind.HEAD),
				GitRef("main", GitRefKind.LOCAL_BRANCH),
				GitRef("v1", GitRefKind.TAG),
			)
			assertThat(entries.first().commit.isMerge).isTrue()
			assertThat(entries.map { it.graph!!.laneCount }.max()).isEqualTo(2)
			assertThat(entries.last().commit.subject).isEqualTo("base")
			assertThat(entries.last().graph!!.bottom).isEmpty()
		}

	@Test
	fun `the log is read in parts`() =
		runTest {
			repeat(5) { git.commit("c$it", "a" to "$it") }
			git.repo.history.openLog(LogQuery()).use { log ->
				assertThat(log.next(2).map { it.commit.subject }).containsExactly("c4", "c3").inOrder()
				assertThat(log.isAtEnd).isFalse()
				assertThat(log.next(10).map { it.commit.subject }).containsExactly("c2", "c1", "c0").inOrder()
				assertThat(log.isAtEnd).isTrue()
			}
		}

	@Test
	fun `the log is filtered`() =
		runTest {
			val first = git.commit("Add parser", "src/a" to "1")
			git.commit("Fix it", "docs/b" to "1")

			assertThat(log(LogQuery(text = "PARSER")).map { it.commit.hash }).containsExactly(first.hash)
			assertThat(log(LogQuery(text = first.hash.take(7))).map { it.commit.hash }).containsExactly(first.hash)
			assertThat(log(LogQuery(path = "src")).map { it.commit.hash }).containsExactly(first.hash)
			assertThat(log(LogQuery(author = "test"))).hasSize(2)
			assertThat(log(LogQuery(author = "nobody"))).isEmpty()
			assertThat(log(LogQuery(since = System.currentTimeMillis() + 100_000))).isEmpty()
			assertThat(log(LogQuery(text = "fix")).single().graph).isNull()
		}

	@Test
	fun `the files of the first commit are all new`() =
		runTest {
			val first = git.commit("first", "a" to "1", "b" to "1")
			val parent = git.repo.history.parentOf(first.hash)
			assertThat(parent).isEqualTo(GitVersion.Empty)
			assertThat(git.repo.history.changes(parent, GitVersion.Commit(first.hash)).map { it.type }.toSet()).containsExactly(ChangeType.ADDED)
		}

	@Test
	fun `comparing with the disk leaves out ignored files`() =
		runTest {
			git.commit("first", "a" to "1", ".gitignore" to "build/\n")
			git.write("a", "2")
			git.write("build/out", "1")
			assertThat(git.repo.history.changes(GitVersion.Commit("HEAD"), GitVersion.WorkTree).map { it.path }).containsExactly("a")
		}

	@Test
	fun `a renamed file is compared with its old name, and its history goes on under that`() =
		runTest {
			val text = (1..20).joinToString("\n", postfix = "\n")
			git.commit("add", "old" to text)
			git.commit("edit", "old" to text.replace("7\n", "seven\n"))
			git.commit("rename", "old" to null, "new" to text.replace("7\n", "seven\n").replace("9\n", "nine\n"))

			val change = git.repo.history.changes(GitVersion.Commit("HEAD~1"), GitVersion.Commit("HEAD")).single()
			assertThat(change.type).isEqualTo(ChangeType.RENAMED)
			assertThat(change.oldPath).isEqualTo("old")

			val diff = git.repo.history.diff("new", GitVersion.Commit("HEAD~1"), GitVersion.Commit("HEAD"), oldPath = "old")
			assertThat(diff.added to diff.removed).isEqualTo(2 to 2)

			assertThat(git.repo.history.fileHistory("new").map { it.commit.subject to it.path })
				.containsExactly("rename" to "new", "edit" to "old", "add" to "old")
				.inOrder()
		}

	@Test
	fun `blame tells the commit of each line`() =
		runTest {
			val first = git.commit("first", "a" to "1\n2\n")
			val second = git.commit("second", "a" to "1\ntwo\n")
			git.write("a", "1\ntwo\n3\n")

			val lines = git.repo.history.blame("a")

			assertThat(lines.map { it.text to it.hash }).containsExactly("1" to first.hash, "two" to second.hash, "3" to null).inOrder()
			assertThat(lines.first().summary).isEqualTo("first")
		}

	@Test
	fun `the commits that another branch does not have`() =
		runTest {
			git.commit("base", "a" to "1")
			git.repo.branches.create("feature")
			git.commit("one", "a" to "2")
			git.commit("two", "a" to "3")
			assertThat(git.repo.history.commitsBetween("main", "feature").map { it.subject }).containsExactly("two", "one").inOrder()
			assertThat(git.repo.history.commitsBetween("feature", "main")).isEmpty()
			assertThat(git.repo.history.countBetween("main", "feature")).isEqualTo(2)
			val pages = (0..2).map { skip -> git.repo.history.commitsBetween("main", "feature", limit = 1, skip = skip).map { it.subject } }
			assertThat(pages).containsExactly(listOf("two"), listOf("one"), emptyList<String>()).inOrder()
		}

	@Test
	fun `a diff has the lines around the changes and the changed parts`() {
		val old = (1..30).joinToString("\n") { "line $it" }
		val new = old.replace("line 5\n", "line five\n").replace("line 25", "line 25\nadded")

		val diff = DiffBuilder.build(old.toByteArray(), new.toByteArray())

		assertThat(diff.hunks).hasSize(2)
		val lines = diff.hunks.first().lines
		assertThat(lines.map { it.text })
			.containsExactly("line 2", "line 3", "line 4", "line 5", "line five", "line 6", "line 7", "line 8")
			.inOrder()
		assertThat(lines[3]).isEqualTo(DiffLine(DiffLine.Kind.REMOVED, "line 5", 5, null, 5..5))
		assertThat(lines[4]).isEqualTo(DiffLine(DiffLine.Kind.ADDED, "line five", null, 5, 5..8))
		assertThat(DiffBuilder.build(old.toByteArray(), new.toByteArray(), DiffBuilder.WHOLE_FILE).hunks.single().lines).hasSize(32)
	}

	@Test
	fun `a diff of a file without lines or with binary content`() {
		assertThat(DiffBuilder.build(ByteArray(0), "a\n".toByteArray()).hunks.single().lines)
			.containsExactly(DiffLine(DiffLine.Kind.ADDED, "a", null, 1))
		assertThat(DiffBuilder.build(byteArrayOf(0, 1), "a\n".toByteArray()).isBinary).isTrue()
		assertThat(DiffBuilder.build("a b".toByteArray(), "a  b".toByteArray(), ignoreWhitespace = true).hunks).isEmpty()
	}

	@Test
	fun `a file that is tracked is compared even if it is ignored`() =
		runTest {
			git.commit("first", "a.txt" to "1\n", "build/kept" to "1\n")
			git.commit("second", ".gitignore" to "/a.txt\nbuild/\n")
			git.write("a.txt", "22\n")
			git.write("build/kept", "22\n")
			git.write("build/made", "1\n")

			val head = GitVersion.Commit("HEAD")
			assertThat(git.repo.history.changes(head, GitVersion.WorkTree).map { it.path }).containsExactly("a.txt", "build/kept")
			assertThat(git.repo.history.patch(head, GitVersion.WorkTree).decodeToString()).contains("+++ b/build/kept")
		}

	@Test
	fun `a remote branch whose commit is missing does not keep the log closed`() =
		runTest {
			val hash = git.commit("first", "a" to "1").hash
			git.write(".git/refs/remotes/origin/main", hash.replaceRange(0, 4, if (hash.startsWith("0000")) "1111" else "0000") + "\n")

			assertThat(log().map { it.commit.subject }).containsExactly("first")
		}

	@Test
	fun `the history of a file does not take an older one with the same name for it`() =
		runTest {
			val text = (1..20).joinToString("\n")
			git.commit("first", "old" to text, "new" to "unrelated")
			git.commit("second", "new" to null)
			git.commit("third", "old" to null, "new" to text)
			git.commit("fourth", "new" to "$text\n21")

			val history = git.repo.history.fileHistory("new")
			assertThat(history.map { it.commit.subject to it.path })
				.containsExactly("fourth" to "new", "third" to "new", "first" to "old")
				.inOrder()
		}

	@Test
	fun `a cancelled read of the log loses no commits`() =
		runTest {
			repeat(20) { git.commit("commit $it", "a" to "1".repeat(it + 1)) }
			val waiting = LinkedBlockingQueue<Runnable>()
			val caller =
				object : CoroutineDispatcher() {
					override fun dispatch(
						context: CoroutineContext,
						block: Runnable,
					) = waiting.put(block)
				}
			// All commits have to be read for the only one that matches, so that the caller waits
			val query = LogQuery(text = "commit 0")
			val wasCancelled =
				generateSequence { Unit }.take(50).any {
					runBlocking {
						git.repo.history.openLog(query).use { log ->
							val job = CoroutineScope(caller).launch { log.next(1) }
							waiting.take().run()
							if (job.isCompleted) return@runBlocking false
							// The commit is read, and only has to get back to the caller
							val delivery = waiting.take()
							job.cancel()
							delivery.run()
							assertThat(job.isCancelled).isTrue()
							assertThat(log.next(1).map { it.commit.subject }).containsExactly("commit 0")
							true
						}
					}
				}
			assertThat(wasCancelled).isTrue()
		}

	@Test
	fun `a changed submodule shows its commits`() =
		runTest {
			Git.init().setDirectory(git.file("sub")).call().use { sub ->
				fun commit(message: String) =
					sub.commit().setMessage(message).setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call().name
				val first = commit("one")
				git.repo.workTree.commit(CommitRequest("submodule", listOf("sub")))
				val second = commit("two")

				val head = GitVersion.Commit("HEAD")
				assertThat(git.repo.history.changes(head, GitVersion.WorkTree).map { it.path }).containsExactly("sub")
				assertThat(git.repo.history.content("sub", head)!!.decodeToString()).isEqualTo("Subproject commit $first\n")
				assertThat(git.repo.history.content("sub", GitVersion.WorkTree)!!.decodeToString()).isEqualTo("Subproject commit $second\n")
				val diff = git.repo.history.diff("sub", head, GitVersion.WorkTree)
				assertThat(diff.added to diff.removed).isEqualTo(1 to 1)
			}
		}
}
