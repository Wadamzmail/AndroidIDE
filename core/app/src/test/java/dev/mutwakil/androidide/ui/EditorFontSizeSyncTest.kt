package dev.mutwakil.androidide.ui

import android.app.Application
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.widget.CodeEditor
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EditorFontSizeSyncTest {
	private val editor = CodeEditor(RuntimeEnvironment.getApplication()).apply { setTextSize(14f) }
	private val saves = mutableListOf<Float>()
	private val sync = EditorFontSizeSync(editor, 6f..32f, saved = { saves.lastOrNull() ?: 14f }, save = { saves += it })

	@After
	fun release() = editor.release()

	private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

	@Test
	fun `a pinch saves the size once, when it rests`() {
		for (size in 15..20) {
			editor.setTextSize(size.toFloat())
			pass(16)
		}
		assertThat(saves).isEmpty()

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
		assertThat(saves.single()).isWithin(0.01f).of(20f)
	}

	@Test
	fun `closing the editor saves the size without waiting`() {
		editor.setTextSize(20f)
		sync.flush()
		assertThat(saves).hasSize(1)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
	}

	@Test
	fun `a size that the editor has makes no new layout`() {
		val layout = editor.layout
		sync.apply(14f)
		assertThat(editor.layout).isSameInstanceAs(layout)
		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).isEmpty()

		val before = editor.textSizePx
		sync.apply(18f)
		assertThat(editor.textSizePx).isGreaterThan(before)
	}

	@Test
	fun `a size saved by another editor does not undo a newer pinch`() {
		editor.setTextSize(20f)
		sync.apply(16f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves.single()).isWithin(0.01f).of(20f)
	}

	@Test
	fun `an older pinch does not undo a newer one of an editor that closed`() {
		val other = CodeEditor(RuntimeEnvironment.getApplication()).apply { setTextSize(14f) }
		val otherSync = EditorFontSizeSync(other, 6f..32f, saved = { saves.lastOrNull() ?: 14f }) {
			saves += it
			sync.apply(it)
		}
		editor.setTextSize(20f)
		other.setTextSize(22f)
		otherSync.flush()
		other.release()

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves.single()).isWithin(0.01f).of(22f)
		assertThat(editor.textSizePx).isEqualTo(other.textSizePx)
	}

	@Test
	fun `an older pinch is not saved while a newer one waits`() {
		val other = CodeEditor(RuntimeEnvironment.getApplication()).apply { setTextSize(14f) }
		EditorFontSizeSync(other, 6f..32f, saved = { saves.lastOrNull() ?: 14f }, save = { saves += it })
		editor.setTextSize(20f)
		pass(100)
		other.setTextSize(22f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves.single()).isWithin(0.01f).of(22f)
		other.release()
	}

	@Test
	fun `sizes saved in quick succession are all used and not saved again`() {
		sync.apply(16f)
		val before = editor.textSizePx
		sync.apply(18f)
		assertThat(editor.textSizePx).isGreaterThan(before)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).isEmpty()
	}

	@Test
	fun `a size out of range is not saved`() {
		editor.setTextSize(50f)
		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).isEmpty()
	}
}
