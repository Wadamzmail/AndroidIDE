package dev.mutwakil.androidide.fragments.output

import android.os.Looper
import androidx.fragment.app.FragmentActivity
import com.blankj.utilcode.util.Utils
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.viewmodel.LogViewModel
import io.github.rosemoe.sora.event.ContentChangeEvent
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class, qualifiers = "w411dp-h891dp-xhdpi")
class LogViewFragmentTest {
	class Logs : LogViewModel()

	class LogsFragment : LogViewFragment<Logs>() {
		override val viewModel = Logs()

		override fun isSimpleFormattingEnabled() = false

		override fun getShareableFilename() = "logs"
	}

	@Before
	fun setUp() {
		System.setProperty("androidide.test.mode", "true")
		Utils.init(RuntimeEnvironment.getApplication())
	}

	@After
	fun tearDown() {
		System.clearProperty("androidide.test.mode")
	}

	@Test
	fun `edits the editor on the thread that draws it`() {
		val controller = Robolectric.buildActivity(FragmentActivity::class.java)
		controller.get().setTheme(R.style.Theme_AndroidIDE)
		val activity = controller.setup().get()
		val fragment = LogsFragment()
		activity.supportFragmentManager
			.beginTransaction()
			.add(android.R.id.content, fragment)
			.commitNow()
		val editor = fragment.currentEditor!!
		val threads = CopyOnWriteArrayList<Thread>()
		editor.subscribeEvent(ContentChangeEvent::class.java) { _, _ -> threads += Thread.currentThread() }

		try {
			waitUntil { threads.isNotEmpty() }
			for (i in 1..20) {
				fragment.viewModel.submit("line $i")
				waitUntil { "line $i\n" in editor.text.toString() }
			}

			assertThat(threads.toSet()).containsExactly(Looper.getMainLooper().thread)
		} finally {
			controller.pause().stop().destroy()
		}
	}

	private fun waitUntil(condition: () -> Boolean) {
		val end = System.nanoTime() + 20_000_000_000
		while (!condition()) {
			check(System.nanoTime() < end) { "Timed out" }
			shadowOf(Looper.getMainLooper()).idle()
			Thread.sleep(5)
		}
	}
}
