package dev.mutwakil.androidide.ui

import android.app.Application
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.event.TextSizeChangeEvent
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
	private val editors = mutableListOf<CodeEditor>()
	private val syncs = mutableListOf<EditorFontSizeSync>()
	private val saves = mutableListOf<Float>()

	/** An editor as in the app, where all of them are told of each save. */
	private fun openEditor(): CodeEditor {
		val editor = CodeEditor(RuntimeEnvironment.getApplication()).apply { setTextSize(14f) }
		editors += editor
		syncs += EditorFontSizeSync(editor, 6f..32f, ::save)
		return editor
	}

	private fun save(size: Float) {
		saves += size
		syncs.forEach { it.onSaved(size) }
	}

	private val editor = openEditor()

	@After
	fun release() {
		syncs.forEach { it.flush() }
		editors.forEach { it.release() }
	}

	private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

	private fun assertAllHave(size: Float) {
		val expected = CodeEditor(RuntimeEnvironment.getApplication()).apply { setTextSize(size) }
		for (editor in editors) assertThat(editor.textSizePx).isWithin(0.05f).of(expected.textSizePx)
		expected.release()
	}

	@Test
	fun `a pinch saves the size once, when it rests`() {
		for (size in 15..20) {
			editor.setTextSize(size.toFloat())
			pass(16)
		}
		assertThat(saves).isEmpty()

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
		assertAllHave(20f)
	}

	@Test
	fun `closing the editor saves the size without waiting`() {
		editor.setTextSize(20f)
		syncs.single().flush()
		assertThat(saves).hasSize(1)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
	}

	@Test
	fun `a size that the editor has makes no new layout`() {
		// Setting the text size is what lays out the text
		var changes = 0
		editor.subscribeEvent(TextSizeChangeEvent::class.java) { _, _ -> changes++ }
		save(14f)
		assertThat(changes).isEqualTo(0)

		save(18f)
		assertThat(changes).isEqualTo(1)
		assertAllHave(18f)
	}

	@Test
	fun `a saved size is not saved again by the editors that use it`() {
		openEditor()
		save(16f)
		save(18f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).containsExactly(16f, 18f).inOrder()
		assertAllHave(18f)
	}

	@Test
	fun `of two pinches the last one is saved`() {
		val other = openEditor()
		editor.setTextSize(20f)
		pass(100)
		other.setTextSize(22f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
		assertAllHave(22f)
	}

	@Test
	fun `the last pinch is saved though its editor closes first`() {
		val other = openEditor()
		editor.setTextSize(20f)
		other.setTextSize(22f)
		syncs.last().flush()

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
		assertAllHave(22f)
	}

	@Test
	fun `a pinch that ends where it began takes the other editors with it`() {
		val other = openEditor()
		editor.setTextSize(20f)
		other.setTextSize(16f)
		other.setTextSize(14f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertAllHave(14f)
	}

	@Test
	fun `a size chosen in the settings replaces a pinch that waits`() {
		editor.setTextSize(20f)
		save(17f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).containsExactly(17f)
		assertAllHave(17f)
	}

	@Test
	fun `a file that opens during a pinch does not lose it`() {
		editor.setTextSize(20f)
		openEditor()
		syncs.last().apply(14f)

		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).hasSize(1)
		assertAllHave(20f)
	}

	@Test
	fun `a size out of range is not saved`() {
		editor.setTextSize(50f)
		pass(EditorFontSizeSync.SAVE_DELAY_MS)
		assertThat(saves).isEmpty()
	}
}
