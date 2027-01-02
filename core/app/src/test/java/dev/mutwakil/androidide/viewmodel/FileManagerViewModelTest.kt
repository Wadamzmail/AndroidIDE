package dev.mutwakil.androidide.viewmodel

import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class FileManagerViewModelTest {
	@get:Rule
	val folder = TemporaryFolder()

	private val moved = mutableListOf<Pair<String, String>>()

	@Subscribe
	fun onRenamed(event: FileRenameEvent) {
		moved += event.file.toRelativeString(folder.root) to event.newFile.toRelativeString(folder.root)
	}

	private fun transfer(
		source: File,
		directory: File,
		isMoved: Boolean,
		opened: List<File>,
	): File {
		var result: File? = null
		EventBus.getDefault().register(this)
		try {
			FileManagerViewModel().transfer(source, directory, isMoved, opened, null) { result = it }
			val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
			while (result == null) {
				check(System.nanoTime() < end) { "Waited for too long" }
				shadowOf(Looper.getMainLooper()).idle()
				Thread.sleep(5)
			}
		} finally {
			EventBus.getDefault().unregister(this)
		}
		return result!!
	}

	@Test
	fun `the editors of files in a moved directory are told where they are now`() {
		val source = folder.newFolder("source")
		val open = File(source, "deep/a.txt").apply { parentFile!!.mkdirs() }.apply { writeText("") }
		val other = folder.newFile("other.txt")

		transfer(source, folder.newFolder("target"), isMoved = true, listOf(open, other))

		assertThat(moved).containsExactly("source" to "target/source", "source/deep/a.txt" to "target/source/deep/a.txt").inOrder()
	}

	@Test
	fun `a copy tells no editor anything`() {
		val source = folder.newFile("a.txt")
		val copy = transfer(source, folder.root, isMoved = false, listOf(source))
		assertThat(copy.name).isEqualTo("a_copy.txt")
		assertThat(moved).isEmpty()
	}
}
