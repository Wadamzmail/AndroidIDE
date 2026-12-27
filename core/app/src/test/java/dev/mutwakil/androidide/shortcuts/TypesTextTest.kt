package dev.mutwakil.androidide.shortcuts

import android.app.Application
import android.view.KeyEvent
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A binding on a plain key must not swallow what is typed in the code editor; Ctrl+S must still work there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TypesTextTest {
	private fun check(
		keyCode: Int,
		metaState: Int,
		expected: Boolean,
	) {
		val event = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
		assertWithMessage("key $keyCode with meta $metaState").that(event.typesText()).isEqualTo(expected)
	}

	@Test
	fun keysThatWriteOrDeleteText() {
		listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DEL)
			.forEach { check(it, 0, expected = true) }
		check(KeyEvent.KEYCODE_A, KeyEvent.META_SHIFT_ON, expected = true)
	}

	@Test
	fun shortcutsAndKeysThatWriteNothing() {
		check(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON, expected = false)
		check(KeyEvent.KEYCODE_1, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON, expected = false)
		check(KeyEvent.KEYCODE_ESCAPE, 0, expected = false)
		check(KeyEvent.KEYCODE_F4, 0, expected = false)
	}
}
