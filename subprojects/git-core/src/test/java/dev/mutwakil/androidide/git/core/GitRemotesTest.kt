package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.PushRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.api.Git
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class GitRemotesTest {
	@get:Rule
	val git = GitTestRepository()

	private lateinit var bare: File

	@Before
	fun createRemote() {
		bare = git.newDirectory("remote.git")
		Git
			.init()
			.setBare(true)
			.setDirectory(bare)
			.setInitialBranch("main")
			.call()
			.close()
	}

	private val remotes
		get() = git.repo.remotes

	private suspend fun pushedMain() {
		remotes.add("origin", bare.toURI().toString())
		git.commit("base", "a" to "1\n")
		assertThat(remotes.push(PushRequest("origin", "main"))).isEqualTo(PushOutcome.Pushed)
	}

	/** Commits in another clone, and pushes from it. */
	private fun commitElsewhere(
		path: String,
		text: String,
	) {
		val dir = git.newDirectory("other-$path")
		Git
			.cloneRepository()
			.setURI(bare.toURI().toString())
			.setDirectory(dir)
			.call()
			.use {
				it.repository.config.setString("gpg", null, "format", "openpgp")
				File(dir, path).writeText(text)
				it.add().addFilepattern(path).call()
				it
					.commit()
					.setMessage("elsewhere")
					.setAuthor("Other", "other@example.com")
					.setCommitter("Other", "other@example.com")
					.setSign(false)
					.call()
				it.push().call()
			}
	}

	@Test
	fun `the first push sets the upstream`() =
		runTest {
			pushedMain()
			val main =
				git.repo.branches
					.list()
					.single { !it.isRemote }
			assertThat(main.upstream).isEqualTo("origin/main")
			assertThat(main.ahead).isEqualTo(0)

			git.commit("next", "a" to "2\n")
			assertThat(
				git.repo.branches
					.current()!!
					.ahead,
			).isEqualTo(1)
			assertThat(remotes.push(PushRequest("origin", "main"))).isEqualTo(PushOutcome.Pushed)
			assertThat(remotes.push(PushRequest("origin", "main"))).isEqualTo(PushOutcome.UpToDate)
		}

	@Test
	fun `an upstream that could not be saved is saved with the next push`() =
		runTest {
			git.commit("base", "a" to "1\n")
			remotes.add("origin", bare.toURI().toString())
			val lock = File(git.dir, ".git/config.lock").apply { createNewFile() }
			runCatching { remotes.push(PushRequest("origin", "main")) }
			assertThat(lock.delete()).isTrue()
			remotes.push(PushRequest("origin", "main"))

			JGitRepository(git.dir).use { assertThat(it.branches.current()!!.upstream).isEqualTo("origin/main") }
		}

	/** Runs [change] while the config cannot be saved, and checks that nothing is shown that is not on disk. */
	private suspend fun failsToSave(change: suspend () -> Unit) {
		val before = remotes.list()
		val lock = git.file(".git/config.lock").apply { createNewFile() }
		assertThat(runCatching { change() }.isFailure).isTrue()
		assertThat(lock.delete()).isTrue()
		assertThat(remotes.list()).isEqualTo(before)
	}

	@Test
	fun `a remote that could not be added or removed in the config is shown as it is there`() =
		runTest {
			pushedMain()
			failsToSave { remotes.add("other", bare.toURI().toString()) }
			failsToSave { remotes.setUrl("origin", "https://example.com/a.git") }
			failsToSave { git.repo.branches.setUpstream("main", null) }
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/main")
			failsToSave { remotes.remove("origin") }

			remotes.remove("origin")
			assertThat(remotes.list()).isEmpty()
			assertThat(git.file(".git/config").readText()).doesNotContain("origin")
		}

	@Test
	fun `a change of the config that fails takes no other one back`() =
		runTest {
			git.commit("base", "a" to "1\n")
			remotes.add("origin", "https://example.com/a.git")
			val repository = Git.open(git.dir).repository
			val isChanged = CountDownLatch(1)
			val failing =
				thread {
					runCatching {
						repository.changeConfig {
							setString("remote", "origin", "url", "https://example.com/failed.git")
							isChanged.countDown()
							// Long enough for the other one to be done if it did not wait
							Thread.sleep(300)
							throw IOException()
						}
					}
				}
			isChanged.await()
			repository.changeConfig { setString("remote", "other", "url", "https://example.com/b.git") }
			failing.join()

			// As after a push, which builds on what is in the memory
			repository.config.save()
			assertThat(remotes.list().map { it.fetchUrl }).containsExactly("https://example.com/a.git", "https://example.com/b.git")
			repository.close()
		}

	@Test
	fun `a push that is cancelled from its progress goes to no other place`() =
		runTest {
			val second = git.newDirectory("second.git").also { Git.init().setBare(true).setDirectory(it).call().close() }
			git.commit("first", "a" to "1")
			remotes.add("origin", bare.toURI().toString())
			git.file(".git/config").appendText("[remote \"origin\"]\n\tpushurl = ${bare.toURI()}\n\tpushurl = ${second.toURI()}\n")

			val outcome =
				runCatching {
					remotes.push(PushRequest("origin", "main")) {
						// The first place has it
						if (File(bare, "refs/heads/main").exists()) throw CancellationException()
					}
				}
			assertThat(outcome.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
		}

	@Test
	fun `a token in place of the user is in no message`() =
		runTest {
			git.commit("first", "a" to "1")
			git.file(".git/config").appendText("[remote \"origin\"]\n\turl = http://secret@localhost:1/a.git\n\tfetch = +refs/heads/*:refs/remotes/origin/*\n")

			for (access in listOf<suspend () -> Unit>({ remotes.fetch("origin") }, { remotes.push(PushRequest("origin", "main")) })) {
				val messages = generateSequence(runCatching { access() }.exceptionOrNull()!!) { it.cause }.map { it.message.orEmpty() }.toList()
				assertThat(messages.first()).contains("localhost:1/a.git")
				assertThat(messages.filter { "secret" in it }).isEmpty()
			}
		}

	@Test
	fun `a push does not replace what the branch was told to track meanwhile`() =
		runTest {
			git.commit("base", "a" to "1\n")
			remotes.add("origin", bare.toURI().toString())
			Git.open(git.dir).use { other ->
				val isHeld = CountDownLatch(1)
				val holder =
					thread {
						synchronized(RepositoryLocks.of(other.repository).config) {
							isHeld.countDown()
							try {
								// The push is done, and waits for the config
								val end = System.nanoTime() + 20_000_000_000
								while (!File(bare, "refs/heads/main").exists() && System.nanoTime() < end) Thread.sleep(5)
								Thread.sleep(300)
								other.repository.changeConfig { track("main", "origin", "chosen") }
							} catch (_: InterruptedException) {
								// The push failed
							}
						}
					}
				var isPushed = false
				try {
					isHeld.await()
					remotes.push(PushRequest("origin", "main"))
					isPushed = true
				} finally {
					if (!isPushed) holder.interrupt()
					holder.join()
				}
			}

			assertThat(git.file(".git/config").readText()).contains("merge = refs/heads/chosen")
		}

	@Test
	fun `nothing is pushed to a remote that is not there`() =
		runTest {
			pushedMain()
			git.repo.branches.createTag("v1", "HEAD")

			for (push in listOf<suspend () -> Unit>(
				{ remotes.push(PushRequest("gone", "main")) },
				{ remotes.pushTag("gone", "v1") },
				{ remotes.deleteBranch("gone", "main") },
			)) {
				assertThat(runCatching { push() }.exceptionOrNull()).isInstanceOf(GitException.NoRemote::class.java)
			}
		}

	@Test
	fun `a push is refused while the remote has more, also a forced one until it is fetched`() =
		runTest {
			pushedMain()
			commitElsewhere("b", "1\n")
			git.commit("mine", "a" to "2\n")

			assertThat(remotes.push(PushRequest("origin", "main"))).isEqualTo(PushOutcome.RemoteHasMore)
			assertThat(remotes.push(PushRequest("origin", "main", forceWithLease = true))).isEqualTo(PushOutcome.RemoteHasMore)

			val shown = remotes.lastFetched("origin", "main")
			remotes.fetch()
			// The user has not seen what is new there
			assertThat(remotes.push(PushRequest("origin", "main", forceWithLease = true, lease = shown))).isEqualTo(PushOutcome.RemoteHasMore)
			val main = git.repo.branches.current()!!
			assertThat(main.ahead to main.behind).isEqualTo(1 to 1)
			assertThat(remotes.push(PushRequest("origin", "main", forceWithLease = true))).isEqualTo(PushOutcome.Pushed)
		}

	@Test
	fun `pulling merges or rebases`() =
		runTest {
			pushedMain()
			commitElsewhere("b", "1\n")
			git.commit("mine", "a" to "2\n")
			val mine = git.repo.history.commit("HEAD").hash
			runCatching { remotes.pull(PullRequest("origin", "main", rebase = true, fastForward = MergeOptions.FastForward.ONLY)) }
				.onSuccess { assertThat(it).isNotIn(listOf(GitResult.Done, GitResult.UpToDate)) }
			assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(mine)
			git.write("a", "local\n")

			assertThat(remotes.pull(PullRequest("origin", "main", rebase = true))).isEqualTo(GitResult.Done)
			assertThat(git.subjects()).containsExactly("mine", "elsewhere", "base").inOrder()
			assertThat(git.file("a").readText()).isEqualTo("local\n")

			assertThat(remotes.pull(PullRequest("origin", "main"))).isEqualTo(GitResult.UpToDate)
			commitElsewhere("c", "1\n")
			assertThat(remotes.pull(PullRequest("origin", "main"))).isEqualTo(GitResult.Done)
			assertThat(git.file("c").exists()).isTrue()
			assertThat(git.file("a").readText()).isEqualTo("local\n")
		}

	@Test
	fun `a remote branch is checked out as a local one that tracks it`() =
		runTest {
			pushedMain()
			git.repo.branches.create("feature")
			remotes.push(PushRequest("origin", "feature"))
			git.repo.branches.checkout("main")
			git.repo.branches.delete("feature")

			git.repo.branches.checkout("origin/feature")

			val current = git.repo.branches.current()!!
			assertThat(current.name to current.upstream).isEqualTo("feature" to "origin/feature")

			git.repo.branches.checkout("main")
			assertThat(remotes.deleteBranch("origin", "feature")).isEqualTo(PushOutcome.Pushed)
			assertThat(
				git.repo.branches
					.list()
					.map { it.name },
			).doesNotContain("origin/feature")
		}

	@Test
	fun `commits are pushed up to one of them, and tags`() =
		runTest {
			pushedMain()
			val one = git.commit("one", "a" to "2\n")
			git.commit("two", "a" to "3\n")
			// Not what a branch called like the commit has
			git.repo.branches.create(one.hash, checkout = false)
			git.repo.branches.create(one.hash.uppercase(), checkout = false)
			remotes.push(PushRequest("origin", "main", upTo = one.hash))
			assertThat(
				git.repo.branches
					.current()!!
					.ahead,
			).isEqualTo(1)

			git.repo.branches.createTag("v1", one.hash)
			assertThat(remotes.pushTag("origin", "v1")).isEqualTo(PushOutcome.Pushed)
			Git.open(bare).use { assertThat(it.tagList().call()).hasSize(1) }
		}

	@Test
	fun `remotes are added, changed and removed`() =
		runTest {
			assertThat(runCatching { remotes.fetch() }.exceptionOrNull()).isInstanceOf(GitException.NoRemote::class.java)
			pushedMain()
			remotes.add("fork", "https://example.com/fork.git")
			remotes.setUrl("fork", "https://example.com/other.git")
			assertThat(remotes.list().map { it.name }).containsExactly("origin", "fork")
			assertThat(remotes.list().single { it.name == "fork" }.pushUrl).isEqualTo("https://example.com/other.git")
			assertThat(remotes.defaultRemote("main")).isEqualTo("origin")

			remotes.remove("origin")
			assertThat(remotes.list().map { it.name }).containsExactly("fork")
			assertThat(
				git.repo.branches
					.list()
					.map { it.name to it.upstream },
			).containsExactly("main" to null)
		}

	@Test
	fun `progress is told`() =
		runTest {
			remotes.add("origin", bare.toURI().toString())
			git.commit("base", "a" to "1")
			val tasks = mutableListOf<String>()
			remotes.push(PushRequest("origin", "main")) { tasks += it.task }
			assertThat(tasks).isNotEmpty()
		}

	@Test
	fun `a remote over SSH is refused with its reason`() =
		runTest {
			git.commit("base", "a" to "1\n")
			for (url in listOf("git@github.com:me/project.git", "ssh://git@github.com/me/project.git")) {
				if (git.repo.remotes.list().none { it.name == "ssh" }) git.repo.remotes.add("ssh", url) else git.repo.remotes.setUrl("ssh", url)
				val failure = runCatching { git.repo.remotes.fetch("ssh") }.exceptionOrNull()
				assertThat((failure as GitException.SshNotSupported).url).isEqualTo(url)
			}
		}

	@Test
	fun `a forced push over a branch that was never fetched is refused`() =
		runTest {
			pushedMain()
			git.file(".git/refs/remotes/origin/main").delete()
			git.repo.workTree.commit(CommitRequest("other base", emptyList(), amend = true, author = GitTestRepository.AUTHOR))

			assertThat(remotes.push(PushRequest("origin", "main", forceWithLease = true))).isEqualTo(PushOutcome.RemoteHasMore)
			assertThat(remotes.push(PushRequest("origin", "main", remoteBranch = "new", forceWithLease = true))).isEqualTo(PushOutcome.Pushed)
		}

	@Test
	fun `an SSH URL only matters for what uses it`() =
		runTest {
			pushedMain()
			val config = git.file(".git/config")
			val before = config.readText()
			// Only the first one is used to fetch
			config.appendText("[remote \"origin\"]\n\turl = git@example.com:a/b.git\n")
			remotes.fetch("origin")
			config.writeText(before)
			config.appendText("[remote \"origin\"]\n\tpushurl = git@example.com:a/b.git\n")

			remotes.fetch("origin")
			assertThat(runCatching { remotes.push(PushRequest("origin", "main")) }.exceptionOrNull()).isInstanceOf(GitException.SshNotSupported::class.java)

			remotes.setUrl("origin", "git@example.com:a/b.git")
			config.appendText("[remote \"origin\"]\n\tpushurl = ${bare.toURI()}\n")
			assertThat(remotes.push(PushRequest("origin", "main"))).isEqualTo(PushOutcome.UpToDate)
			assertThat(runCatching { remotes.fetch("origin") }.exceptionOrNull()).isInstanceOf(GitException.SshNotSupported::class.java)
		}

	@Test
	fun `what was pushed is told if another place of the remote fails`() =
		runTest {
			remotes.add("origin", bare.toURI().toString())
			git.file(".git/config").appendText("[remote \"origin\"]\n\tpushurl = ${bare.toURI()}\n\tpushurl = file:///nowhere/b.git\n")
			val first = git.commit("first", "a" to "1")

			val outcome = remotes.push(PushRequest("origin", "main")) as PushOutcome.Incomplete
			assertThat(outcome.pushed.single()).startsWith("main (file:")
			assertThat(outcome.place).contains("nowhere")
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/main")
			assertThat(git.repo.history.commit("origin/main").hash).isEqualTo(first.hash)
			// Nothing was pushed this time
			assertThat(runCatching { remotes.push(PushRequest("origin", "main")) }.isFailure).isTrue()

			git.repo.branches.createTag("v1", "HEAD")
			assertThat((remotes.pushTag("origin", "v1") as PushOutcome.Incomplete).pushed.single()).startsWith("v1 (")
		}

	@Test
	fun `a remote is not removed while one of its branches is locked`() =
		runTest {
			pushedMain()
			val lock = git.file(".git/refs/remotes/origin/main.lock").apply { createNewFile() }
			assertThat(runCatching { remotes.remove("origin") }.exceptionOrNull()).isInstanceOf(GitException.Locked::class.java)
			assertThat(remotes.list().map { it.name }).containsExactly("origin")
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/main")

			lock.delete()
			remotes.remove("origin")
			assertThat(remotes.list()).isEmpty()
			assertThat(git.repo.branches.list().map { it.name }).containsExactly("main")
		}

	@Test
	fun `a refused tag does not hide that the branch was pushed`() =
		runTest {
			pushedMain()
			git.repo.branches.create("other")
			git.commit("other", "b" to "1")
			git.repo.branches.createTag("v1", "HEAD")
			remotes.pushTag("origin", "v1")
			git.repo.branches.deleteTag("v1")
			git.repo.branches.create("feature", "main")
			git.commit("second", "a" to "22\n")
			git.repo.branches.createTag("v1", "HEAD")

			val outcome = remotes.push(PushRequest("origin", "feature", tags = true)) as PushOutcome.Rejected

			assertThat(outcome.pushed).containsExactly("feature")
			assertThat(outcome.reason).contains("v1")
			assertThat(git.repo.branches.current()?.upstream).isEqualTo("origin/feature")
		}
}
