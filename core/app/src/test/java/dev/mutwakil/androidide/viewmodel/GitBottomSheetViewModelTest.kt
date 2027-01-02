package dev.mutwakil.androidide.viewmodel

import android.app.Application
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.preferences.internal.GitPreferences
import dev.mutwakil.androidide.projects.IProjectManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.eclipse.jgit.api.Git
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GitBottomSheetViewModelTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val root by lazy { temp.newFolder("repository") }
	private val project by lazy { File(root, "app").apply { mkdirs() } }
	private lateinit var viewModel: GitBottomSheetViewModel

	@Before
	fun openProject() {
		Git.init().setDirectory(root).call().use {
			// Whoever runs the tests may have asked git for signatures that JGit cannot make
			it.repository.config.setBoolean("commit", null, "gpgsign", false)
			it.repository.config.setString("gpg", null, "format", "openpgp")
			it.repository.config.save()
			for (path in listOf("app/a", "app/b")) File(project.parentFile, path).apply { parentFile!!.mkdirs() }.writeText("1")
			it.add().addFilepattern(".").call()
			it.commit().setMessage("first").setAuthor("T", "t@example.com").setCommitter("T", "t@example.com").call()
		}
		mockkObject(IProjectManager.Companion, GitPreferences)
		every { IProjectManager.getInstance() } returns mockk(relaxed = true) { every { projectDirPath } returns project.path }
		every { GitPreferences.userName } returns "Tester"
		every { GitPreferences.userEmail } returns "tester@example.com"
		viewModel = GitBottomSheetViewModel(credentialsManager = mockk(relaxed = true), isNetworkConnected = { true })
	}

	@After
	fun close() {
		viewModel.onCleared()
		unmockkObject(IProjectManager.Companion, GitPreferences)
	}

	private fun waitUntil(condition: () -> Boolean) {
		val end = System.nanoTime() + 20_000_000_000
		while (true) {
			shadowOf(Looper.getMainLooper()).idle()
			if (condition()) return
			check(System.nanoTime() < end) { "Timed out in ${viewModel.gitStatus.value}" }
			Thread.sleep(10)
		}
	}

	@Test
	fun `what was selected in a project below the root of its repository is committed`() {
		for (name in listOf("a", "b")) File(project, name).writeText("22")
		viewModel.refreshStatus()
		waitUntil { viewModel.gitStatus.value.unstaged.size == 2 }

		var isDone = false
		viewModel.commitChanges("second", listOf("app/a")) { isDone = true }
		waitUntil { isDone && viewModel.gitStatus.value.unstaged.size == 1 }
		assertThat(
			viewModel.gitStatus.value.unstaged
				.single(),
		).isEqualTo(FileChange("app/b", ChangeType.MODIFIED))
		assertThat(viewModel.gitStatus.value.staged).isEmpty()
	}

	@Test
	fun `a project below the root of its repository is opened once`() {
		waitUntil { viewModel.initJob?.isCompleted == true }
		val (opened, first) = viewModel.currentRepository to viewModel.initJob
		assertThat(opened).isNotNull()

		// Not while the first one runs, as nothing would be compared then
		viewModel.initializeRepository()
		assertThat(viewModel.initJob).isNotSameInstanceAs(first)
		waitUntil { viewModel.initJob?.isCompleted == true }
		assertThat(viewModel.currentRepository).isSameInstanceAs(opened)
	}
}
