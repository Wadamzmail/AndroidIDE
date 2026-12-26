package dev.mutwakil.androidide.viewmodel

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

class BackgroundStatusTest {
	private lateinit var viewModel: EditorViewModel

	@Before
	fun setup() {
		// LiveData posts to a main thread this test does not have.
		ArchTaskExecutor.getInstance().setDelegate(
			object : TaskExecutor() {
				override fun executeOnDiskIO(runnable: Runnable) = runnable.run()

				override fun postToMainThread(runnable: Runnable) = runnable.run()

				override fun isMainThread() = true
			},
		)
		viewModel = EditorViewModel()
	}

	@After
	fun tearDown() = ArchTaskExecutor.getInstance().setDelegate(null)

	private fun update(
		status: String?,
		isSlotOwnedElsewhere: Boolean = false,
	) = viewModel.updateBackgroundStatus(isSlotOwnedElsewhere, status)

	@Test
	fun `the replaced message returns after indexing hands over to stubs and both end`() {
		viewModel.statusText = "Build successful"
		update("Indexing (1/2)")
		update("Stubs (0/3)")
		update("Stubs (2/3)")
		assertThat(viewModel.statusText).isEqualTo("Stubs (2/3)")
		update(null)
		assertThat(viewModel.statusText).isEqualTo("Build successful")
	}

	@Test
	fun `a running build keeps the slot`() {
		viewModel.statusText = "Building"
		update("Stubs (0/3)", isSlotOwnedElsewhere = true)
		assertThat(viewModel.statusText).isEqualTo("Building")
	}

	@Test
	fun `a message written meanwhile survives`() {
		update("Stubs (0/3)")
		viewModel.statusText = "Build failed"
		update(null)
		assertThat(viewModel.statusText).isEqualTo("Build failed")
	}
}
