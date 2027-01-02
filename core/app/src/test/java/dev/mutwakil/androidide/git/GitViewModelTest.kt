package dev.mutwakil.androidide.git

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.GitUiState.Availability
import dev.mutwakil.androidide.git.core.GitCredentialsManager
import dev.mutwakil.androidide.git.core.GitException
import dev.mutwakil.androidide.git.core.GitRepository
import dev.mutwakil.androidide.git.core.GitRepositoryManager
import dev.mutwakil.androidide.git.core.GitRepositoryWatcher
import dev.mutwakil.androidide.git.core.GitWorkTree.ConflictSide
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitStatus
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogQuery
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.PushRequest
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.ResetMode
import dev.mutwakil.androidide.resources.R
import io.mockk.coEvery
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.transport.URIish
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GitViewModelTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val runner = GitTaskRunner()
	private val dir by lazy { temp.newFolder("project") }
	private var store = ViewModelStore()
	private lateinit var viewModel: GitViewModel
	private var project: File? = null

	@Before
	fun createRepository() {
		initRepository(dir)
		viewModel = newViewModel()
	}

	private fun initRepository(dir: File) {
		Git
			.init()
			.setDirectory(dir)
			.setInitialBranch("main")
			.call()
			.use {
				// Whoever runs the tests may have asked git for signatures that JGit cannot make
				it.repository.config.setBoolean("commit", null, "gpgsign", false)
				it.repository.config.setString("gpg", null, "format", "openpgp")
				it.repository.config.save()
			}
	}

	/** Opens another project that has a repository. */
	private fun switchTo(other: File) {
		project = other
		viewModel.refresh()
		waitUntil { viewModel.fileOf("a") == File(other, "a") && viewModel.state.value.availability == Availability.READY }
	}

	/** In a store of its own, as the one of an editor. */
	private fun newViewModel(author: () -> GitAuthor? = { GitAuthor("Tester", "tester@example.com") }): GitViewModel {
		store = ViewModelStore()
		val factory =
			viewModelFactory {
				initializer {
					GitViewModel(
						runner = runner,
						credentials = GitCredentialsManager(RuntimeEnvironment.getApplication()),
						projectDir = { project ?: dir },
						isNetworkConnected = { true },
						author = author,
					)
				}
			}
		return ViewModelProvider(store, factory)[GitViewModel::class.java].also { it.saveFiles = { true } }
	}

	/** Ends the view model as closing the editor does, with all that runs in its scope. */
	@After
	fun closeEditor() = store.clear()

	private fun write(
		path: String,
		text: String,
	) = File(dir, path).apply { parentFile?.mkdirs() }.writeText(text)

	private fun waitUntil(condition: () -> Boolean) {
		val end = System.nanoTime() + 20_000_000_000
		while (true) {
			shadowOf(Looper.getMainLooper()).idle()
			if (condition()) return
			check(System.nanoTime() < end) { "Timed out in ${viewModel.state.value}, ${viewModel.dialogs.value}, ${viewModel.console.value}" }
			Thread.sleep(10)
		}
	}

	/** Waits for all operations that were launched, also those that have not begun. */
	private fun waitForAll() {
		val isDone = AtomicBoolean()
		runner.afterAll { isDone.set(true) }
		waitUntil(isDone::get)
	}

	/** Waits for [run], which has to succeed. */
	private fun succeeds(run: () -> Unit) {
		run()
		waitForAll()
		assertThat(viewModel.dialogs.value.filterIsInstance<GitDialog.Failure>()).isEmpty()
	}

	private fun commit(
		message: String,
		vararg files: Pair<String, String>,
	) {
		files.forEach { (path, text) -> write(path, text) }
		val paths = files.map { it.first }
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.run { changes + untracked }.map { it.path }.containsAll(paths) }
		viewModel.setChecked(paths, true)
		viewModel.setMessage(message)
		viewModel.commit(push = false, watermarkText = null)
		waitUntil {
			viewModel.state.value.status.run { changes + untracked }.none { it.path in paths } &&
				viewModel.draft.value.message.isEmpty() && viewModel.task.value == null
		}
	}

	private inline fun <reified T : GitDialog> dialog(): T {
		waitUntil { viewModel.dialogs.value.any { it is T } }
		return viewModel.dialogs.value.filterIsInstance<T>().single().also(viewModel::close)
	}

	@Test
	fun `only checked files are committed`() {
		write("a", "1")
		write("b", "1")
		commit("first", "a" to "1")

		assertThat(viewModel.state.value.status.untracked.map { it.path }).containsExactly("b")
		assertThat(viewModel.draft.value.checked).isEmpty()
		assertThat(viewModel.state.value.headLabel).isEqualTo("main")
		assertThat(viewModel.console.value.map { it.text }).contains("git commit")
	}

	@Test
	fun `amending takes the last message, and gives it back`() {
		commit("first", "a" to "1")
		viewModel.setAmend(true)
		waitUntil { viewModel.draft.value.message == "first" }
		viewModel.setAmend(false)
		waitUntil { viewModel.draft.value.message.isEmpty() }
	}

	@Test
	fun `a checkout over local changes offers to stash them`() {
		commit("first", "a" to "1\n", "b" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("second", "a" to "2\n2\n")
		write("a", "local change\n")

		viewModel.checkout("main")
		val refused = dialog<GitDialog.LocalChanges>()
		assertThat(refused.paths).containsExactly("a")
		assertThat(viewModel.state.value.headLabel).isEqualTo("feature")

		refused.force!!.invoke()
		waitUntil { viewModel.state.value.headLabel == "main" }
		assertThat(File(dir, "a").readText()).isEqualTo("1\n")
	}

	@Test
	fun `a merge with conflicts is shown, resolved and finished`() {
		commit("base", "a" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("theirs", "a" to "theirs\n")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "a" to "ours!\n")

		viewModel.merge("feature")
		dialog<GitDialog.Conflicts>()
		waitUntil {
			viewModel.state.value.status.conflicted
				.isNotEmpty()
		}
		assertThat(viewModel.state.value.status.state).isEqualTo(GitOperationState.MERGING)
		assertThat(
			viewModel.state.value.status.conflicted
				.single()
				.type,
		).isEqualTo(ChangeType.CONFLICTED)

		viewModel.resolve("a", "both\n")
		waitUntil {
			viewModel.state.value.status.conflicted
				.isEmpty()
		}
		viewModel.continueOperation()
		waitUntil { viewModel.state.value.status.state == GitOperationState.NONE && viewModel.state.value.status.isClean }
	}

	@Test
	fun `committing a cherry-pick with conflicts goes on with the next one`() {
		commit("base", "a" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("one", "a" to "theirs\n")
		commit("two", "b" to "1\n")
		viewModel.showLog()
		waitUntil { viewModel.logState.value.entries.size == 3 }
		val picked = viewModel.logState.value.entries.take(2).map { it.commit }.reversed()
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "a" to "ours!\n")

		viewModel.cherryPick(picked)
		dialog<GitDialog.Conflicts>()
		viewModel.resolve("a", "both\n")
		waitUntil { viewModel.state.value.status.run { state == GitOperationState.CHERRY_PICKING && conflicted.isEmpty() } }
		viewModel.setMessage("one")
		viewModel.commit(push = false, watermarkText = null)

		waitUntil { File(dir, "b").exists() && viewModel.state.value.status.state == GitOperationState.NONE }
	}

	@Test
	fun `the log follows the repository and its filters`() {
		commit("Add parser", "a" to "1")
		viewModel.showLog()
		waitUntil { viewModel.logState.value.entries.size == 1 }
		commit("Fix it", "a" to "22")
		waitUntil { viewModel.logState.value.entries.size == 2 }

		viewModel.setLogQuery(LogQuery(text = "parser"))
		waitUntil { viewModel.logState.value.run { !isLoading && entries.map { it.commit.subject } == listOf("Add parser") } }
		viewModel.selectCommit(
			viewModel.logState.value.entries
				.single()
				.commit,
		)
		waitUntil { viewModel.logState.value.details != null }
		assertThat(
			viewModel.logState.value.details!!
				.changes
				.map { it.path },
		).containsExactly("a")
	}

	@Test
	fun `nothing is done when the open files cannot be saved`() {
		commit("first", "a" to "1")
		viewModel.saveFiles = { false }
		viewModel.createBranch("feature", null, checkout = true)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.state.value.headLabel).isEqualTo("main")
	}

	@Test
	fun `operations go on when the editor is closed`() {
		commit("first", "a" to "1")
		val gate = CompletableDeferred<Unit>()
		viewModel.saveFiles = {
			gate.await()
			true
		}
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.task.value != null }

		closeEditor()
		gate.complete(Unit)

		waitUntil { File(dir, ".git/HEAD").readText().trim() == "ref: refs/heads/feature" }
	}

	@Test
	fun `a project without a repository can get one`() {
		closeEditor()
		File(dir, ".git").deleteRecursively()
		viewModel = newViewModel()
		waitUntil { viewModel.state.value.availability == Availability.NO_REPOSITORY }
		viewModel.initRepository()
		waitUntil { viewModel.state.value.availability == Availability.READY }
	}

	@Test
	fun `changes that an operation left in the stash are offered until there is an answer`() {
		commit("first", "a" to "1\n", "b" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("second", "a" to "2\n2\n")
		write("a", "local change\n")
		viewModel.checkout("main", CheckoutMode.SMART)
		// They conflict, so they stay in the stash
		dialog<GitDialog.Failure>()
		closeEditor()
		Git.open(dir).use { it.reset().setMode(ResetCommand.ResetType.HARD).call() }

		viewModel = newViewModel()
		dialog<GitDialog.Confirm>()
		closeEditor()

		viewModel = newViewModel()
		dialog<GitDialog.Confirm>().decline!!.invoke()
		waitUntil { runBlocking { viewModel.query { stashes.unrestored() }.getOrThrow() } == null }
		waitUntil { viewModel.state.value.stashes.size == 1 }
	}

	@Test
	fun `a project below the root of its repository is opened with the whole repository`() {
		commit("first", "a" to "1", "app/b" to "1")
		closeEditor()
		project = File(dir, "app")
		viewModel = newViewModel()
		waitUntil { viewModel.state.value.availability == Availability.READY }

		assertThat(viewModel.state.value.status.isClean).isTrue()
		assertThat(viewModel.fileOf("app/b")!!.canonicalFile).isEqualTo(File(dir, "app/b").canonicalFile)
		assertThat(viewModel.pathOf(File(dir.canonicalFile, "a"))).isEqualTo("a")
	}

	@Test
	fun `the changes of the user are yours, also when they come out of a stash or are rebased`() {
		commit("first", "a" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		// Of another length, as git can take a file of the same length and time for unchanged
		commit("second", "a" to "22\n")

		fun acceptYours() {
			waitUntil { viewModel.state.value.status.conflicted.isNotEmpty() }
			viewModel.resolveWith(listOf("a"), viewModel.state.value.yours)
			waitUntil { viewModel.state.value.status.conflicted.isEmpty() }
		}
		write("a", "mine\n")
		viewModel.checkout("main", CheckoutMode.SMART)
		dialog<GitDialog.Failure>()
		acceptYours()
		assertThat(File(dir, "a").readText()).isEqualTo("mine\n")

		commit("mine", "a" to "mine\n")
		viewModel.rebase("feature")
		dialog<GitDialog.Conflicts>()
		acceptYours()
		assertThat(File(dir, "a").readText()).isEqualTo("mine\n")
		viewModel.abortOperation()
		dialog<GitDialog.Confirm>().action()
		waitUntil { viewModel.state.value.status.state == GitOperationState.NONE }

		viewModel.merge("feature")
		dialog<GitDialog.Conflicts>()
		acceptYours()
		assertThat(File(dir, "a").readText()).isEqualTo("mine\n")
	}

	@Test
	fun `a commit is only made on what was shown`() {
		commit("first", "a" to "1")
		viewModel.createBranch("other", null, checkout = false)
		waitUntil { viewModel.state.value.branches.size == 2 }
		fun subjects(ref: String) = runBlocking { viewModel.query { history.openLog(LogQuery(refs = listOf(ref))).use { log -> log.next(9).map { it.commit.subject } } }.getOrThrow() }

		fun isRefused() = assertThat(dialog<GitDialog.Failure>().message).isEqualTo(UiText(R.string.git_error_head_moved))
		write("a", "22")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("a"), true)
		viewModel.setMessage("mine")
		for (amend in listOf(false, true)) {
			viewModel.setAmend(amend)
			viewModel.checkout("other")
			viewModel.commit(push = false, watermarkText = null)
			isRefused()
			assertThat(subjects("refs/heads/other")).containsExactly("first")
			waitUntil { viewModel.state.value.headLabel == "other" }
			viewModel.checkout("main")
			waitUntil { viewModel.state.value.headLabel == "main" }
		}

		// The commit to amend is not the last one any more, on the same branch
		viewModel.setAmend(false)
		viewModel.commit(push = false, watermarkText = null)
		viewModel.setAmend(true)
		viewModel.commit(push = false, watermarkText = null)
		isRefused()
		assertThat(subjects("refs/heads/main")).containsExactly("mine", "first").inOrder()
	}

	@Test
	fun `history is only edited on the branch that its dialog was opened on`() {
		commit("first", "a" to "1")
		commit("second", "a" to "22")
		commit("third", "a" to "333")
		viewModel.createBranch("other", null, checkout = false)
		waitUntil { viewModel.state.value.branches.size == 2 }
		fun tip(ref: String) = runBlocking { viewModel.query { history.commit(ref) }.getOrThrow() }
		val (second, third) = tip("HEAD~1") to tip("HEAD")
		val shown = viewModel.state.value.shown

		viewModel.openRebaseEditor(second)
		val editor = dialog<GitDialog.RebaseEditor>()
		editor.plan.update { it.withAction(1, RebaseAction.DROP) }
		viewModel.dropCommits(listOf(third))
		val drop = dialog<GitDialog.Confirm>()
		// It has the same commits
		viewModel.checkout("other")
		waitUntil { viewModel.state.value.headLabel == "other" }

		val edits =
			listOf(
				{ viewModel.rebaseInteractively(editor) },
				{ drop.action() },
				{ viewModel.reword(GitDialog.Reword(third, shown), "changed") },
				{ viewModel.squash(GitDialog.Squash(listOf(second, third), shown), "changed") },
			)
		for (edit in edits) {
			edit()
			dialog<GitDialog.Failure>()
			assertThat(tip("refs/heads/other").hash).isEqualTo(third.hash)
		}
		viewModel.reword(GitDialog.Reword(third, viewModel.state.value.shown), "changed")
		waitUntil { tip("refs/heads/other").subject == "changed" }
		assertThat(tip("refs/heads/main").hash).isEqualTo(third.hash)
	}

	@Test
	fun `a merge is committed without changes that are not its own and not checked`() {
		commit("first", "a" to "1", "mine" to "1", "checked" to "1")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("theirs", "a" to "22")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "b" to "1")
		for (path in listOf("mine", "checked")) write(path, "changed")
		Git.open(dir).use {
			it
				.merge()
				.include(it.repository.findRef("feature"))
				.setCommit(false)
				.call()
		}
		viewModel.refresh()
		waitUntil { viewModel.state.value.run { required == setOf("a") && status.unstaged.size == 2 } }

		viewModel.setChecked(listOf("checked"), true)
		viewModel.setMessage("merged")
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.state.value.run { status.state == GitOperationState.NONE && status.changes.size == 1 } }
		assertThat(viewModel.state.value.status.changes.map { it.path }).containsExactly("mine")
		assertThat(File(dir, "mine").readText()).isEqualTo("changed")
		Git.open(dir).use { assertThat(it.repository.parseCommit(it.repository.resolve("HEAD")).parentCount).isEqualTo(2) }
	}

	@Test
	fun `only files in the repository have a path in it`() {
		waitUntil { viewModel.state.value.availability == Availability.READY }
		assertThat(viewModel.pathOf(File(dir, "..a/b"))).isEqualTo("..a/b")
		for (file in listOf(dir, dir.parentFile!!, File(dir.parentFile, "other"))) assertThat(viewModel.pathOf(file)).isNull()
	}

	@Test
	fun `what changes the current branch is not done on another one`() {
		commit("first", "a" to "1")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("theirs", "b" to "1")
		val theirs = runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() }
		viewModel.createBranch("other", "main", checkout = false)
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }

		val operations =
			listOf(
				{ viewModel.merge("feature") },
				{ viewModel.rebase("feature") },
				{ viewModel.cherryPick(listOf(theirs)) },
				{ viewModel.pull(PullRequest(".", "feature")) },
			)
		for (operation in operations) {
			// It waits for the checkout, which the user does not see yet
			viewModel.checkout("other")
			operation()
			assertThat(dialog<GitDialog.Failure>().message).isEqualTo(UiText(R.string.git_error_head_moved))
			assertThat(File(dir, "b").exists()).isFalse()
			waitUntil { viewModel.state.value.headLabel == "other" }
			viewModel.checkout("main")
			waitUntil { viewModel.state.value.headLabel == "main" }
		}
		viewModel.merge("feature")
		waitUntil { File(dir, "b").exists() }
	}

	@Test
	fun `a branch and a tag are made at the commit that was shown`() {
		commit("first", "a" to "1")
		val state = viewModel.state.value
		commit("second", "a" to "22")

		viewModel.createBranch("feature", state.newBranch.startPoint, checkout = false)
		viewModel.createTag("v1", state.newTag!!.revision, "")
		waitForAll()
		for (ref in listOf("refs/heads/feature", "refs/tags/v1")) {
			assertThat(runBlocking { viewModel.query { history.commit(ref).subject }.getOrThrow() }).isEqualTo("first")
		}
	}

	@Test
	fun `a merge can be committed if the last commit was to be amended before it`() {
		commit("first", "a" to "1")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("theirs", "b" to "1")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "c" to "1")
		viewModel.setAmend(true)
		waitUntil { viewModel.draft.value.message == "ours" }

		Git.open(dir).use {
			it
				.merge()
				.include(it.repository.findRef("feature"))
				.setCommit(false)
				.call()
		}
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.state == GitOperationState.MERGING }
		waitUntil { viewModel.draft.value.message.isEmpty() }
		assertThat(viewModel.draft.value.amend).isFalse()
		viewModel.setMessage("merged")
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.state.value.status.state == GitOperationState.NONE }
		assertThat(runBlocking { viewModel.query { history.commit("HEAD").subject }.getOrThrow() }).isEqualTo("merged")
	}

	@Test
	fun `a repository that cannot be opened is not taken for none`() {
		closeEditor()
		val config = File(dir, ".git/config")
		val head = File(dir, ".git/HEAD")
		for (file in listOf(config, head)) {
			val content = file.readText()
			file.writeText("[broken")
			viewModel = newViewModel()
			waitUntil { viewModel.state.value.availability !in listOf(Availability.LOADING, Availability.READY) }
			assertThat(viewModel.state.value.availability).isEqualTo(Availability.FAILED)
			assertThat(viewModel.state.value.error).isNotEmpty()

			file.writeText(content)
			viewModel.refresh()
			waitUntil { viewModel.state.value.availability == Availability.READY }
			assertThat(viewModel.state.value.error).isNull()
			closeEditor()
		}
	}

	@Test
	fun `a project in a repository that cannot be opened is not taken for one without`() {
		closeEditor()
		val inner = File(dir, "projects/inner").apply { mkdirs() }
		project = inner
		val head = File(dir, ".git/HEAD")
		val content = head.readText()
		head.writeText("[broken")
		viewModel = newViewModel()
		waitUntil { viewModel.state.value.availability !in listOf(Availability.LOADING, Availability.READY) }
		assertThat(viewModel.state.value.availability).isEqualTo(Availability.FAILED)
		assertThat(viewModel.state.value.error).contains(File(dir, ".git").canonicalPath)

		head.writeText(content)
		viewModel.refresh()
		waitUntil { viewModel.state.value.availability == Availability.READY }
	}

	/** Waits when it is asked for the watermark, and counts the watchers. */
	private class Waiting(
		repository: GitRepository,
	) : GitRepository by repository {
		private val repository = repository
		val isAsked = CompletableDeferred<Unit>()
		val watchers = AtomicInteger()

		override suspend fun isCommitWatermarkEnabled(): Boolean {
			isAsked.complete(Unit)
			awaitCancellation()
		}

		override fun createWatcher(
			scope: CoroutineScope,
			debounceDelay: Duration,
			context: CoroutineContext,
			onGitStateChanged: suspend () -> Unit,
		): GitRepositoryWatcher {
			watchers.incrementAndGet()
			return repository.createWatcher(scope, debounceDelay, context, onGitStateChanged)
		}
	}

	@Test
	fun `nothing is watched if the editor is closed while the repository is opened`() {
		closeEditor()
		val waiting = Waiting(runBlocking { GitRepositoryManager.openRepository(dir)!! })
		mockkObject(GitRepositoryManager)
		try {
			coEvery { GitRepositoryManager.openRepository(any()) } returns waiting
			viewModel = newViewModel()
			waitUntil { waiting.isAsked.isCompleted }
			closeEditor()
			waitForAll()
			assertThat(waiting.watchers.get()).isEqualTo(0)
		} finally {
			unmockkObject(GitRepositoryManager)
		}
	}

	@Test
	fun `one operation waits for another, and a cancelled one stops`() =
		runBlocking {
			val gate = CompletableDeferred<Unit>()
			val order = mutableListOf<String>()
			val title = UiText(0)
			val first =
				runner.launch(title, "first", isCancellable = true) {
					gate.await()
					order += "first"
				}
			val second = runner.launch(title, "second") { order += "second" }
			waitUntil { runner.running.value?.isCancellable == true }
			assertThat(order).isEmpty()

			runner.cancel()
			first.join()
			second.join()

			assertThat(order).containsExactly("second")
			assertThat(runner.running.value).isNull()
		}

	@Test
	fun `operations run in the order in which they were given`() {
		val order = Collections.synchronizedList(mutableListOf<Int>())
		for (i in 0 until 500) {
			if (i % 2 == 0) runner.launch(UiText(0), "$i") { order += i } else runner.afterAll { order += i }
		}
		waitUntil { order.size == 500 }
		assertThat(order).isInOrder()
	}

	@Test
	fun `nothing that was asked or typed in one repository is done in the next one`() {
		commit("first", "a" to "1")
		write("a", "changed")
		val other = temp.newFolder("other").also(::initRepository)
		File(other, "a").writeText("other")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("a"), true)
		viewModel.setMessage("message")
		viewModel.deleteFiles(viewModel.state.value.status.changes)
		waitUntil { viewModel.dialogs.value.isNotEmpty() }
		val confirm = viewModel.dialogs.value.single() as GitDialog.Confirm

		switchTo(other)

		assertThat(viewModel.dialogs.value).isEmpty()
		assertThat(viewModel.draft.value).isEqualTo(CommitDraft())
		confirm.action()
		waitForAll()
		assertThat(viewModel.console.value.map { it.text }).doesNotContain("rm a")
		assertThat(File(other, "a").exists()).isTrue()
	}

	@Test
	fun `an operation that ends after the project was closed asks nothing in the next one`() {
		commit("first", "a" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("second", "a" to "2\n2\n")
		write("a", "local change\n")
		val gate = CompletableDeferred<Unit>()
		viewModel.saveFiles = { gate.await().let { true } }
		viewModel.checkout("main")
		waitUntil { viewModel.task.value != null }

		switchTo(temp.newFolder("other").also(::initRepository))
		gate.complete(Unit)

		waitUntil { viewModel.task.value == null }
		assertThat(viewModel.console.value.last().text).isEqualTo("a")
		assertThat(viewModel.dialogs.value).isEmpty()
	}

	@Test
	fun `a project in another one has its own repository, or that of the other one`() {
		commit("first", "a" to "1")
		val nested = File(dir, "nested").apply { mkdirs() }
		project = nested
		viewModel.setMessage("message")
		write("b", "1")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.untracked.isNotEmpty() }
		assertThat(viewModel.fileOf("a")).isEqualTo(File(dir, "a"))
		assertThat(viewModel.draft.value.message).isEqualTo("message")

		initRepository(nested)
		switchTo(nested)
	}

	@Test
	fun `a message that is typed during a commit stays`() {
		commit("first", "a" to "1")
		write("a", "changed")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("a"), true)
		viewModel.setMessage("second")
		viewModel.setAmend(true)
		val gate = CompletableDeferred<Unit>()
		viewModel.saveFiles = { gate.await().let { true } }
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.task.value != null }

		viewModel.setMessage("third")
		gate.complete(Unit)

		waitUntil { viewModel.task.value == null }
		assertThat(viewModel.draft.value).isEqualTo(CommitDraft(message = "third"))
	}

	@Test
	fun `open files are saved before they are added or made a patch of`() {
		commit("first", "a" to "1")
		var saved = false
		viewModel.saveFiles = { saved }
		write("b", "1")
		val head = GitVersion.Commit("HEAD")

		viewModel.addToGit(listOf("b"))
		dialog<GitDialog.Failure>()
		viewModel.createPatch("a", head, GitVersion.WorkTree)
		dialog<GitDialog.Failure>()
		Git.open(dir).use { assertThat(it.status().call().added).isEmpty() }

		// Nothing is read from the disk for this one
		viewModel.createPatch("a", head, head)
		waitForAll()
		assertThat(viewModel.dialogs.value).isEmpty()

		saved = true
		viewModel.addToGit(listOf("b"))
		waitUntil { Git.open(dir).use { it.status().call().added } == setOf("b") }
	}

	@Test
	fun `a refused push is only updated on its branch, and asks again for a part of it`() {
		val remote = temp.newFolder("remote")
		Git.init().setBare(true).setInitialBranch("main").setDirectory(remote).call().close()
		commit("first", "a" to "1")
		viewModel.saveRemote(null, "origin", remote.toURI().toString())
		viewModel.push(PushRequest("origin", "main"))
		waitUntil { Git.open(remote).use { it.repository.resolve("main") } != null }
		Git.cloneRepository().setURI(remote.toURI().toString()).setDirectory(temp.newFolder("clone")).call().use {
			it.repository.config.setString("gpg", null, "format", "openpgp")
			File(it.repository.workTree, "theirs").writeText("1")
			it.add().addFilepattern("theirs").call()
			it.commit().setMessage("theirs").setSign(false).call()
			it.push().call()
		}
		commit("second", "b" to "1")
		fun tip(dir: File, name: String = "main") = Git.open(dir).use { it.repository.resolve(name).name }

		val second = tip(dir)
		viewModel.push(PushRequest("origin", "main", upTo = second))
		val refused = dialog<GitDialog.RemoteHasMore>().request

		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		viewModel.updateAndPush(refused, rebase = true)
		dialog<GitDialog.Failure>()
		assertThat(tip(dir, "feature")).isEqualTo(second)

		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		viewModel.updateAndPush(refused, rebase = true)
		assertThat(dialog<GitDialog.Push>()).isEqualTo(GitDialog.Push("main", remote = "origin", remoteBranch = "main"))
		assertThat(File(dir, "theirs").exists()).isTrue()
		assertThat(tip(remote)).isNotEqualTo(tip(dir))

		// Only what was shown is pushed, also if there are others by then
		val preview = runBlocking { viewModel.previewPush("refs/heads/main", "origin", "main").getOrThrow() }
		assertThat(preview.commits.map { it.subject }).containsExactly("second")
		assertThat(preview.count).isEqualTo(1)
		val older = runBlocking { listOf(0, 1).map { viewModel.olderToPush(preview, skip = it).getOrThrow().size } }
		assertThat(older).containsExactly(1, 0).inOrder()
		commit("third", "c" to "1")
		viewModel.push(preview.request("main", forceWithLease = false, tags = false))
		waitUntil { tip(remote) == preview.tip }
		assertThat(tip(dir)).isNotEqualTo(preview.tip)
	}

	@Test
	fun `details are only shown of the commit that is selected`() {
		commit("first", "a" to "1")
		commit("second", "b" to "1")
		viewModel.showLog()
		waitUntil { viewModel.logState.value.entries.size == 2 }
		val (second, first) = viewModel.logState.value.entries.map { it.commit }

		val jobs = viewModel.viewModelScope.coroutineContext.job.children
		val others = jobs.toSet()
		// It can be read at once. If not, it only goes on when this thread is idle
		lateinit var reading: Job
		do {
			viewModel.clearSelection()
			viewModel.selectCommit(second)
			reading = (jobs.toSet() - others).singleOrNull() ?: continue
		} while (viewModel.logState.value.details != null)
		viewModel.selectNext(second)
		waitUntil { reading.isCompleted }
		assertThat(reading.isCancelled).isFalse()
		assertThat(viewModel.logState.value.selection).containsExactly(second.hash, first.hash)
		assertThat(viewModel.logState.value.details).isNull()

		viewModel.selectCommit(first)
		waitUntil { viewModel.logState.value.details?.commit == first }
	}

	@Test
	fun `the last choice for the watermark is the one that is saved`() {
		commit("first", "a" to "1")
		for (i in 0..20) viewModel.setWatermark(i % 2 == 1)
		viewModel.setWatermark(false)
		// Until all are written
		repeat(150) {
			shadowOf(Looper.getMainLooper()).idle()
			Thread.sleep(10)
		}
		assertThat(runBlocking { viewModel.query { isCommitWatermarkEnabled() }.getOrThrow() }).isFalse()
		assertThat(viewModel.watermark.value).isFalse()
	}

	@Test
	fun `the watermark is that of the repository, also if it could not be saved`() {
		commit("first", "a" to "1")
		fun saved() = runBlocking { viewModel.query { isCommitWatermarkEnabled() }.getOrThrow() }
		val lock = File(dir, ".git/config.lock").apply { writeText("") }
		for (enabled in listOf(false, true, false)) viewModel.setWatermark(enabled)
		waitUntil { viewModel.watermark.value }
		assertThat(saved()).isTrue()
		lock.delete()

		// Not in the next repository
		val other = temp.newFolder("other").also(::initRepository)
		viewModel.setWatermark(false)
		switchTo(other)
		assertThat(viewModel.watermark.value).isTrue()
		assertThat(saved()).isTrue()
	}

	/** Lets the first write of the watermark fail, when [mayFail] is completed. */
	private class FailingOnce(
		repository: GitRepository,
	) : GitRepository by repository {
		private val repository = repository
		private val isFirst = AtomicBoolean(true)
		val hasBegun = CompletableDeferred<Unit>()
		val mayFail = CompletableDeferred<Unit>()

		override suspend fun setCommitWatermarkEnabled(enabled: Boolean) {
			if (isFirst.getAndSet(false)) {
				hasBegun.complete(Unit)
				mayFail.await()
				throw IOException("The first write fails")
			}
			repository.setCommitWatermarkEnabled(enabled)
		}
	}

	@Test
	fun `the error of changes that could not be put back tells where they are, and what failed`() {
		val backup = File(dir, ".git/checkout-backup1")
		val error = GitException.NotRestored(backup, IOException("JGit failed", IOException("The disk is full")))

		val text = viewModel.describe(error).get(RuntimeEnvironment.getApplication())
		assertThat(text).contains(backup.path)
		assertThat(text).contains("The disk is full")
	}

	@Test
	fun `only the commit of a rebase that was on the screen is skipped`() {
		commit("first", "a" to "1\n", "b" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("one", "a" to "22\n")
		commit("two", "b" to "22\n")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("main", "a" to "333\n", "b" to "333\n")
		viewModel.checkout("feature")
		waitUntil { viewModel.state.value.headLabel == "feature" }

		fun conflicted() = viewModel.state.value.status.conflicted.map { it.path }
		viewModel.rebase("main")
		waitUntil { conflicted() == listOf("a") }
		val onScreen = viewModel.state.value.status.stop!!
		viewModel.skipCommit(onScreen)
		waitUntil { conflicted() == listOf("b") }
		viewModel.dialogs.value.forEach(viewModel::close)

		// The state is that of the second already, and the button still that of the first
		viewModel.skipCommit(onScreen)
		assertThat(dialog<GitDialog.Failure>().message).isEqualTo(UiText(R.string.git_error_rebase_moved))
		assertThat(conflicted()).containsExactly("b")
	}

	@Test
	fun `a watermark that cannot be read does not stop the rest from being read`() {
		commit("first", "a" to "1")
		File(dir, ".git/config").appendText("[cotg]\n\tcommit-watermark = nonsense\n")
		viewModel.createBranch("other", null, checkout = false)
		waitUntil { viewModel.state.value.branches.size == 2 }
	}

	@Test
	fun `the watermark follows the config when the window is refreshed`() {
		commit("first", "a" to "1")
		runBlocking { viewModel.query { setCommitWatermarkEnabled(false) }.getOrThrow() }
		viewModel.refresh()
		waitUntil { !viewModel.watermark.value }
		viewModel.setWatermark(true)
		viewModel.refresh()
		waitUntil { runBlocking { viewModel.query { isCommitWatermarkEnabled() }.getOrThrow() } }
		assertThat(viewModel.watermark.value).isTrue()
	}

	@Test
	fun `the branch is yours in a squashed merge that another git began`() {
		val status = GitStatus.EMPTY.copy(hasConflicts = true)
		assertThat(GitUiState(status = status).yours).isEqualTo(ConflictSide.THEIRS)
		assertThat(GitUiState(status = status.copy(isOfSquash = true)).yours).isEqualTo(ConflictSide.OURS)
	}

	@Test
	fun `a choice for the watermark is saved if an equal one before it could not be`() {
		commit("first", "a" to "1")
		val failing = FailingOnce(runBlocking { GitRepositoryManager.openRepository(dir)!! })
		mockkObject(GitRepositoryManager)
		try {
			coEvery { GitRepositoryManager.openRepository(any()) } returns failing
			closeEditor()
			viewModel = newViewModel()
			viewModel.refresh()
			waitUntil { viewModel.state.value.availability == Availability.READY }

			viewModel.setWatermark(false)
			waitUntil { failing.hasBegun.isCompleted }
			viewModel.setWatermark(true)
			viewModel.setWatermark(false)
			failing.mayFail.complete(Unit)

			waitUntil { runBlocking { !failing.isCommitWatermarkEnabled() } }
			assertThat(viewModel.watermark.value).isFalse()
		} finally {
			unmockkObject(GitRepositoryManager)
		}
	}

	@Test
	fun `a name that is asked for in one repository commits nothing in the next one`() {
		var author: GitAuthor? = null
		closeEditor()
		viewModel = newViewModel { author }
		write("a", "1")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.untracked.isNotEmpty() }
		viewModel.setMessage("message")
		viewModel.setChecked(listOf("a"), true)
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.dialogs.value.isNotEmpty() }
		val identity = viewModel.dialogs.value.single() as GitDialog.Identity

		val other = temp.newFolder("other").also(::initRepository)
		File(other, "a").writeText("other")
		switchTo(other)
		viewModel.setMessage("message")
		viewModel.setChecked(listOf("a"), true)
		author = GitAuthor("Tester", "tester@example.com")
		identity.retry()
		waitForAll()
		assertThat(viewModel.console.value.map { it.text }).doesNotContain("git commit")
	}

	@Test
	fun `a commit of another branch is not made a fixup`() {
		commit("first", "a" to "1")
		commit("parent", "a" to "22")
		viewModel.createBranch("other", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "other" }
		commit("theirs", "b" to "1")
		val theirs = runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() }
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "c" to "1")
		val ours = runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() }

		viewModel.fixup(theirs)
		dialog<GitDialog.Failure>()
		assertThat(runBlocking { viewModel.query { history.commit("HEAD").hash }.getOrThrow() }).isEqualTo(ours.hash)

		viewModel.fixup(ours)
		// HEAD is at the parent during the rebase too
		waitUntil { runBlocking { viewModel.query { history.commit("HEAD").run { subject == "parent" && hash != theirs.parentHashes.single() } }.getOrThrow() } }
		assertThat(File(dir, "c").exists()).isTrue()
	}

	@Test
	fun `patches that no screen takes do not hold up the next operations`() {
		commit("first", "a" to "1")
		repeat(70) { viewModel.createPatch("$it", GitVersion.Empty, GitVersion.Commit("HEAD")) }
		waitForAll()
		viewModel.createTag("v1", "HEAD", "")
		waitUntil { viewModel.state.value.tags.size == 1 }
	}

	@Test
	fun `the details of another commit are not shown for the selected one`() {
		commit("first", "a" to "1")
		commit("second", "b" to "1")
		viewModel.setLogQuery(LogQuery(refs = listOf("HEAD")))
		waitUntil { viewModel.logState.value.entries.size == 2 }
		val (second, first) = viewModel.logState.value.entries.map { it.commit }
		viewModel.selectCommit(second)
		waitUntil { viewModel.logState.value.details?.commit == second }

		viewModel.selectCommit(first)
		assertThat(viewModel.logState.value.details?.commit).isNotEqualTo(second)
		waitUntil { viewModel.logState.value.details?.commit == first }
		viewModel.selectCommit(first)
		assertThat(viewModel.logState.value.details?.commit).isEqualTo(first)
	}

	@Test
	fun `an undo only takes back the commit on the branch that was shown`() {
		commit("first", "a" to "1")
		commit("second", "a" to "22")
		viewModel.createBranch("other", null, checkout = false)
		waitUntil { viewModel.state.value.branches.size == 2 }
		val second = runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() }

		viewModel.checkout("other")
		viewModel.undoCommit(second)
		dialog<GitDialog.Failure>()
		assertThat(runBlocking { viewModel.query { history.commit("HEAD").hash }.getOrThrow() }).isEqualTo(second.hash)
	}

	@Test
	fun `a merge editor keeps the choices until they are written`() {
		commit("base", "a" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("theirs", "a" to "theirs\n")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		commit("ours", "a" to "ours!\n")
		viewModel.merge("feature")
		dialog<GitDialog.Conflicts>()
		val conflicted = File(dir, "a").readText()

		// Larger than what is read
		write("a", "x".repeat(5 * 1024 * 1024))
		val editor = GitDialog.MergeEditor("a")
		viewModel.open(editor)
		waitUntil { editor.state.value.file != null }
		assertThat(editor.state.value.file!!.exceptionOrNull()).isInstanceOf(GitException.FileTooLarge::class.java)

		write("a", conflicted)
		viewModel.loadConflicts(editor)
		waitUntil { editor.state.value.conflicts.size == 1 }
		assertThat(editor.state.value.isResolved).isFalse()
		viewModel.chooseSides(editor, 0, listOf(ConflictSide.THEIRS, ConflictSide.OURS))

		viewModel.saveFiles = { false }
		viewModel.resolve(editor)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.dialogs.value).containsExactly(editor)
		assertThat(editor.state.value.isResolved).isTrue()

		// Also what the editor of the app saves just before
		viewModel.saveFiles = { write("a", conflicted + "new\n").let { true } }
		viewModel.resolve(editor)
		dialog<GitDialog.Failure>()
		waitUntil { editor.state.value.conflicts.isNotEmpty() }
		assertThat(File(dir, "a").readText()).isEqualTo(conflicted + "new\n")
		assertThat(editor.state.value.choices).isEmpty()
		waitUntil { viewModel.state.value.status.conflicted.size == 1 }

		// The line ends are those on disk, also if git commits others
		viewModel.saveFiles = { true }
		write(".git/info/attributes", "a text eol=crlf\n")
		write("a", conflicted.replace("\n", "\r\n"))
		viewModel.loadConflicts(editor)
		waitUntil { editor.state.value.conflicts.size == 1 }
		viewModel.chooseSides(editor, 0, listOf(ConflictSide.THEIRS, ConflictSide.OURS))
		// Written, but not staged
		write(".git/index.lock", "")
		viewModel.resolve(editor)
		dialog<GitDialog.Failure>()
		assertThat(File(dir, "a").readText()).isEqualTo("theirs\r\nours!\r\n")
		File(dir, ".git/index.lock").delete()
		viewModel.resolve(editor)
		waitUntil { viewModel.dialogs.value.isEmpty() }
		assertThat(File(dir, "a").readText()).isEqualTo("theirs\r\nours!\r\n")
	}

	@Test
	fun `a diff is read again only if it takes more than what was read`() {
		commit("first", "a" to "1\n", "b" to "1\n")
		write("a", "changed\n")
		write("b", "other\n")
		val changes = listOf(FileChange("a", ChangeType.MODIFIED), FileChange("b", ChangeType.MODIFIED))
		val diff = GitDialog.Diff(DiffRequest("", changes, 0, GitVersion.Commit("HEAD"), GitVersion.WorkTree))
		viewModel.open(diff)
		waitUntil { diff.state.value.diff != null }
		val first = diff.state.value.diff!!
		assertThat(first.getOrThrow().toString()).contains("changed")

		viewModel.changeDiff(diff) { it.copy(sideBySide = true) }
		assertThat(diff.state.value).isEqualTo(DiffState(0, sideBySide = true, diff = first))

		viewModel.changeDiff(diff) { it.copy(index = 1) }
		waitUntil { diff.state.value.diff != null }
		assertThat(diff.state.value.diff!!.getOrThrow().toString()).contains("other")

		// One that is opened over another does not stop it
		val under = GitDialog.Diff(diff.request)
		viewModel.open(under)
		viewModel.open(GitDialog.Diff(diff.request.copy(index = 1)))
		waitUntil { under.state.value.diff != null }
	}

	@Test
	fun `a file is only shown as added by the commit that did`() {
		commit("first", "a" to "1\n")
		commit("second", "a" to "2\n2\n")
		val (second, first) = runBlocking { viewModel.query { history.fileHistory("a") }.getOrThrow() }

		// As at the end of a history that is longer than what is read
		viewModel.openRevision(second, null)
		dialog<GitDialog.Diff>().request.let {
			assertThat(it.changes).containsExactly(FileChange("a", ChangeType.MODIFIED))
			assertThat(it.from).isEqualTo(GitVersion.Commit(first.commit.hash))
		}
		viewModel.openRevision(first, null)
		assertThat(dialog<GitDialog.Diff>().request.changes).containsExactly(FileChange("a", ChangeType.ADDED))
	}

	@Test
	fun `a planned rebase is kept if it cannot be done`() {
		commit("first", "a" to "1")
		commit("second", "b" to "1")
		commit("third", "c" to "1")
		viewModel.openRebaseEditor(runBlocking { viewModel.query { history.commit("HEAD~1") }.getOrThrow() })
		waitUntil { viewModel.dialogs.value.isNotEmpty() }
		val editor = viewModel.dialogs.value.single() as GitDialog.RebaseEditor
		viewModel.moveRebaseStep(editor, 1, 0)
		viewModel.setRebaseAction(editor, 0, RebaseAction.REWORD)
		assertThat(editor.editing.value).isEqualTo(0)
		viewModel.setRebaseMessage(editor, "typed")
		assertThat(editor.editing.value).isNull()
		assertThat(editor.plan.value.steps.map { it.commit.subject to it.message }).containsExactly("third" to "typed", "second" to null).inOrder()
		viewModel.setRebaseAction(editor, 0, RebaseAction.REWORD)
		assertThat(editor.editing.value).isEqualTo(0)
		viewModel.setRebaseMessage(editor, null)
		assertThat(editor.plan.value.steps.first().message).isEqualTo("typed")
		viewModel.setRebaseAction(editor, 0, RebaseAction.PICK)
		assertThat(editor.plan.value.steps.first().message).isNull()

		viewModel.saveFiles = { false }
		viewModel.rebaseInteractively(editor)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.dialogs.value).containsExactly(editor)

		// Another branch with the same commits
		viewModel.saveFiles = { true }
		Git.open(dir).use { it.checkout().setCreateBranch(true).setName("other").call() }
		viewModel.rebaseInteractively(editor)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.dialogs.value).containsExactly(editor)
		Git.open(dir).use { it.checkout().setName("main").call() }

		viewModel.rebaseInteractively(editor)
		waitUntil { viewModel.dialogs.value.isEmpty() }
		assertThat(runBlocking { viewModel.query { history.commit("HEAD").subject }.getOrThrow() }).isEqualTo("second")
	}

	@Test
	fun `a planned rebase is kept if a file is in the way`() {
		commit("first", "a" to "1", "b" to "1")
		File(dir, "b").delete()
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("b"), true)
		viewModel.setMessage("second")
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.draft.value.message.isEmpty() && viewModel.task.value == null }
		write("b", "not tracked")
		viewModel.openRebaseEditor(runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() })
		waitUntil { viewModel.dialogs.value.isNotEmpty() }
		val editor = viewModel.dialogs.value.single() as GitDialog.RebaseEditor
		viewModel.setRebaseAction(editor, 0, RebaseAction.DROP)

		viewModel.rebaseInteractively(editor)
		assertThat(dialog<GitDialog.LocalChanges>().paths).containsExactly("b")
		assertThat(viewModel.dialogs.value).containsExactly(editor)

		File(dir, "b").delete()
		viewModel.rebaseInteractively(editor)
		waitUntil { viewModel.dialogs.value.isEmpty() }
		assertThat(File(dir, "b").readText()).isEqualTo("1")
	}

	@Test
	fun `files are only taken for saved without an editor if the project is closed`() {
		commit("first", "a" to "1")
		viewModel.saveFiles = null
		viewModel.createBranch("feature", null, checkout = true)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.state.value.headLabel).isEqualTo("main")

		// Waits behind another operation until then
		val gate = CompletableDeferred<Unit>()
		runner.launch(UiText(0), "first") { gate.await() }
		viewModel.createBranch("feature", null, checkout = true)
		closeEditor()
		gate.complete(Unit)
		waitUntil { File(dir, ".git/HEAD").readText().trim() == "ref: refs/heads/feature" }
	}

	@Test
	fun `a commit is only made on the branch and the commit that were shown`() {
		commit("first", "a" to "1")
		write("a", "changed")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("a"), true)
		viewModel.setMessage("second")

		viewModel.createBranch("feature", null, checkout = true)
		viewModel.commit(push = false, watermarkText = null)
		dialog<GitDialog.Failure>()
		waitUntil { viewModel.state.value.headLabel == "feature" }
		assertThat(viewModel.draft.value).isEqualTo(CommitDraft("second", setOf("a")))

		viewModel.commit(push = false, watermarkText = null)
		viewModel.setMessage("amended")
		viewModel.setAmend(true)
		viewModel.commit(push = false, watermarkText = null)
		dialog<GitDialog.Failure>()
		val log = runBlocking { viewModel.query { history.openLog(LogQuery(refs = listOf("HEAD"))).use { it.next(9) } }.getOrThrow() }
		assertThat(log.map { it.commit.subject }).containsExactly("second", "first").inOrder()
	}

	@Test
	fun `a tag is not taken for the branch of the same name`() {
		commit("first", "a" to "1")
		viewModel.createTag("release", "HEAD", "")
		viewModel.createBranch("work", null, checkout = false)
		viewModel.createBranch("release", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "release" }
		commit("second", "b" to "1")
		viewModel.checkout("work")
		waitUntil { viewModel.state.value.headLabel == "work" }
		waitUntil { viewModel.state.value.otherRefs.toSet() == setOf("main", "release", "refs/tags/release") }

		succeeds { viewModel.merge("refs/tags/release") }
		assertThat(File(dir, "b").exists()).isFalse()
		viewModel.checkout("refs/tags/release")
		waitUntil { viewModel.state.value.branch == null }
		assertThat(File(dir, "b").exists()).isFalse()
		viewModel.merge("release")
		waitUntil { File(dir, "b").exists() }
	}

	@Test
	fun `a tag is not taken for a branch that is called like its full name`() {
		commit("first", "a" to "1")
		viewModel.createTag("release", "HEAD", "")
		viewModel.createBranch("release", null, checkout = false)
		viewModel.createBranch("refs/tags/release", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "refs/tags/release" }
		commit("second", "b" to "1")
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		waitUntil { viewModel.state.value.otherRefs.toSet() == setOf("release", "refs/heads/refs/tags/release", "refs/tags/release") }

		succeeds { viewModel.merge("refs/tags/release") }
		succeeds { viewModel.rebase("refs/tags/release") }
		succeeds { viewModel.createBranch("from-tag", "refs/tags/release", checkout = true) }
		assertThat(File(dir, "b").exists()).isFalse()
		viewModel.checkout("refs/tags/release")
		waitUntil { viewModel.state.value.branch == null }
		assertThat(File(dir, "b").exists()).isFalse()
		viewModel.merge("refs/heads/refs/tags/release")
		waitUntil { File(dir, "b").exists() }

		// And one that is called like the full name of that one
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.headLabel == "main" }
		viewModel.createBranch("refs/heads/refs/tags/release", "main", checkout = false)
		viewModel.merge("refs/heads/refs/tags/release")
		waitForAll()
		assertThat(File(dir, "b").exists()).isTrue()
		viewModel.checkout("refs/heads/refs/heads/refs/tags/release")
		waitUntil { viewModel.state.value.headLabel == "refs/heads/refs/tags/release" }
		viewModel.checkout("refs/heads/refs/tags/release")
		waitUntil { viewModel.state.value.headLabel == "refs/tags/release" }
	}

	@Test
	fun `a commit without a branch is only made on the commit that was shown`() {
		commit("first", "a" to "1")
		commit("second", "b" to "1")
		val (second, first) = runBlocking { viewModel.query { history.openLog(LogQuery()).use { log -> log.next(9).map { it.commit.hash } } }.getOrThrow() }
		viewModel.checkout(second)
		waitUntil { viewModel.state.value.branch == null }
		write("a", "changed")
		viewModel.refresh()
		waitUntil { viewModel.state.value.status.changes.isNotEmpty() }
		viewModel.setChecked(listOf("a"), true)
		viewModel.setMessage("third")

		viewModel.checkout(first)
		viewModel.commit(push = false, watermarkText = null)
		dialog<GitDialog.Failure>()
		assertThat(viewModel.draft.value.message).isEqualTo("third")
		waitUntil { viewModel.state.value.head == first }
		viewModel.commit(push = false, watermarkText = null)
		waitUntil { viewModel.draft.value.message.isEmpty() }
	}

	@Test
	fun `a stash is not open again after another copy of it is stored`() {
		commit("first", "a" to "1")
		for (text in listOf("22", "333")) {
			write("a", text)
			// The list can have it before the file is taken back
			succeeds { viewModel.stash(text, includeUntracked = false) }
			waitUntil { viewModel.state.value.stashes.any { text in it.message } }
		}
		val log = File(dir, ".git/logs/refs/stash")

		val older = viewModel.state.value.stashes[1]

		// What git stash store does, within the same second, as the time tells them apart otherwise
		fun store() {
			val last = log.readLines().last { it.isNotEmpty() }.split(" ")[1]
			log.appendText("$last ${older.hash} Tester <tester@example.com> ${older.storedAt / 1000} +0000\tagain\n")
			write(".git/refs/stash", older.hash + "\n")
		}

		fun refreshTo(count: Int) {
			viewModel.refresh()
			waitUntil { viewModel.state.value.stashes.size == count }
		}
		store()
		refreshTo(3)
		viewModel.toggleStash(viewModel.state.value.stashes[2])
		val opened = viewModel.state.value.openStash!!
		assertThat(opened.hash).isEqualTo(older.hash)
		// The list is only read again if something else changed
		viewModel.createTag("v1", "HEAD", "")
		waitUntil { viewModel.state.value.tags.size == 1 }
		assertThat(viewModel.state.value.openStash).isEqualTo(opened)

		Git.open(dir).use { it.stashDrop().setStashRef(2).call() }
		refreshTo(2)
		// Drop and Pop need an open one
		assertThat(viewModel.state.value.openStash).isNull()
		store()
		refreshTo(3)
		assertThat(viewModel.state.value.stashes.map { it.key }).contains(opened.key)
		assertThat(viewModel.state.value.openStash).isNull()
	}

	@Test
	fun `a reset only moves the branch that was shown`() {
		commit("first", "a" to "1")
		val first = runBlocking { viewModel.query { history.commit("HEAD") }.getOrThrow() }
		commit("second", "a" to "22")
		viewModel.createBranch("other", null, checkout = false)
		waitUntil { viewModel.state.value.run { branches.size == 2 && head != null && head != first.hash } }
		val shown = viewModel.state.value.run { GitDialog.Reset(first, branch, head) }

		// The same branch, but another commit whose hash starts alike
		val alike = shown.head!!.let { it.take(8) + it.drop(8).reversed() }
		viewModel.reset(shown.copy(head = alike), ResetMode.HARD)
		dialog<GitDialog.Failure>()
		assertThat(File(dir, "a").readText()).isEqualTo("22")

		viewModel.checkout("other")
		viewModel.reset(shown, ResetMode.HARD)
		dialog<GitDialog.Failure>()
		assertThat(File(dir, "a").readText()).isEqualTo("22")

		viewModel.checkout("main")
		viewModel.reset(shown, ResetMode.HARD)
		waitUntil { File(dir, "a").readText() == "1" }
		assertThat(viewModel.dialogs.value.filterIsInstance<GitDialog.Failure>()).isEmpty()
	}

	@Test
	fun `open files are saved before they are compared`() {
		commit("first", "a" to "1\n")
		viewModel.saveFiles = { write("a", "typed\n").let { true } }
		val head = GitVersion.Commit("HEAD")
		fun open(to: GitVersion) =
			GitDialog.Diff(DiffRequest("", listOf(FileChange("a", ChangeType.MODIFIED)), 0, head, to)).also {
				viewModel.open(it)
				waitUntil { it.state.value.diff != null }
			}
		open(head)
		assertThat(File(dir, "a").readText()).isEqualTo("1\n")
		assertThat(open(GitVersion.WorkTree).state.value.diff!!.getOrThrow().toString()).contains("typed")
		assertThat(File(dir, "a").readText()).isEqualTo("typed\n")

		viewModel.saveFiles = { false }
		assertThat(open(GitVersion.WorkTree).state.value.diff!!.isFailure).isTrue()
	}

	@Test
	fun `a forced checkout only loses the changes that were shown`() {
		commit("first", "a" to "1\n", "b" to "1\n", "c" to "1\n")
		viewModel.createBranch("feature", null, checkout = true)
		waitUntil { viewModel.state.value.headLabel == "feature" }
		commit("second", "a" to "2\n2\n", "b" to "2\n2\n")
		write("a", "local change\n")
		write("c", "local change\n")
		viewModel.checkout("main")
		val refused = dialog<GitDialog.LocalChanges>()
		assertThat(refused.paths).containsExactly("a")

		// One more is in the way by now
		write("b", "local change\n")
		refused.force!!.invoke()
		val again = dialog<GitDialog.LocalChanges>()
		assertThat(again.paths).containsExactly("a", "b")
		assertThat(File(dir, "a").readText()).isEqualTo("local change\n")

		again.force!!.invoke()
		waitUntil { viewModel.state.value.headLabel == "main" }
		assertThat(listOf("a", "b", "c").map { File(dir, it).readText() }).containsExactly("1\n", "1\n", "local change\n").inOrder()
	}

	@Test
	fun `full names are those of the refs that have them`() {
		commit("first", "a" to "1")
		// JGit does not make a branch that a tag is called like, but one can come first
		viewModel.createBranch("release", null, checkout = true)
		viewModel.createTag("refs/heads/release", "HEAD", "")
		waitUntil { viewModel.state.value.headLabel == "release" }
		commit("second", "b" to "1")
		viewModel.createBranch("refs/remotes/origin/release", null, checkout = false)
		viewModel.checkout("main")
		waitUntil { viewModel.state.value.run { headLabel == "main" && tags.size == 1 && branches.size == 3 && branches.any { it.name == "main" && it.isCurrent } } }
		assertThat(viewModel.state.value.otherRefs).containsExactly("release", "refs/heads/refs/remotes/origin/release", "refs/tags/refs/heads/release")

		succeeds { viewModel.merge("refs/tags/refs/heads/release") }
		assertThat(File(dir, "b").exists()).isFalse()

		Git.open(dir).use {
			// JGit would take the branch for it
			write(".git/refs/remotes/origin/release", it.repository.resolve("refs/heads/main").name + "\n")
			it.remoteAdd().setName("origin").setUri(URIish("https://example.com/a.git")).call()
		}
		viewModel.checkout("refs/remotes/origin/release")
		waitUntil { viewModel.state.value.headLabel != "main" }
		assertThat(viewModel.state.value.headLabel).isEqualTo("origin-release")
		assertThat(File(dir, "b").exists()).isFalse()
	}
}
