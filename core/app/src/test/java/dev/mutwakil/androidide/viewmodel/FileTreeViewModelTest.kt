package dev.mutwakil.androidide.viewmodel

import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.filetree.FileTreeView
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class FileTreeViewModelTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var project: File
	private lateinit var file: File

	@Before
	fun setUp() {
		project = folder.newFolder("Demo")
		file = File(project, "docs/guide/start.md")
		file.parentFile!!.mkdirs()
		file.writeText("")
	}

	private fun model() = FileTreeViewModel(RuntimeEnvironment.getApplication())

	private fun waitFor(condition: () -> Boolean) {
		val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (!condition()) {
			check(System.nanoTime() < end) { "Waited for too long" }
			shadowOf(Looper.getMainLooper()).idle()
			Thread.sleep(5)
		}
	}

	private fun FileTreeViewModel.names() = rows.value.orEmpty().map { it.node.name }

	@Test
	fun `a revealed file is open in the tree, and gone to only once`() {
		val model = model()
		model.open(project)
		model.reveal(file)
		// The rows come on a way of their own, so either can be first
		waitFor { model.revealed.value != null && "start.md" in model.names() }

		val id = model.revealed.value!!
		assertThat(model.names()).containsExactly("Demo", "docs", "guide", "start.md").inOrder()
		assertThat(model.takeRevealed(id)).isTrue()
		assertThat(model.takeRevealed(id)).isFalse()
	}

	@Test
	fun `opening the same project again reads its files, and keeps what is open`() {
		val model = model()
		model.open(project)
		model.reveal(file)
		waitFor { model.revealed.value != null }
		File(project, "docs/new.md").writeText("")
		model.open(project)

		waitFor { "new.md" in model.names() }
		assertThat(model.names()).contains("start.md")
	}

	@Test
	fun `another project does not show files of the one before`() {
		val model = model()
		model.open(project)
		waitFor { model.rows.value != null }
		model.open(folder.newFolder("Other"))

		waitFor { model.names() == listOf("Other") }
	}

	@Test
	fun `the view is the one that was chosen last`() {
		val first = model()
		first.open(project)
		first.show(FileTreeView.PROJECT)
		waitFor { first.view.value == FileTreeView.PROJECT }

		assertThat(model().view.value).isEqualTo(FileTreeView.PROJECT)
	}
}
