package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Some phones and most emulators report a hardware keyboard that the user does not have. The
 * editor must still ask for the soft keyboard and leave the decision to the system.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class IDEEditorSoftKeyboardTest {
	@Test
	fun `a tap shows the soft keyboard on a plain phone`() =
		assertShown(Configuration.KEYBOARD_NOKEYS, Configuration.HARDKEYBOARDHIDDEN_YES)

	@Test
	fun `a tap shows the soft keyboard when a hardware keyboard is reported`() =
		assertShown(Configuration.KEYBOARD_QWERTY, Configuration.HARDKEYBOARDHIDDEN_NO)

	@Test
	fun `a tap shows the soft keyboard when only the hidden flag is wrong`() =
		assertShown(Configuration.KEYBOARD_NOKEYS, Configuration.HARDKEYBOARDHIDDEN_NO)

	private fun assertShown(
		keyboard: Int,
		hidden: Int,
	) {
		val controller = Robolectric.buildActivity(Activity::class.java).setup()
		val activity = controller.get()
		activity.resources.configuration.keyboard = keyboard
		activity.resources.configuration.hardKeyboardHidden = hidden
		val editor = IDEEditor(activity)
		try {
			activity.setContentView(editor)
			shadowOf(Looper.getMainLooper()).idle()

			// What the editor's touch handler calls on a tap.
			editor.showSoftInput()

			val inputMethods = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
			assertThat(shadowOf(inputMethods).isSoftInputVisible).isTrue()
		} finally {
			editor.release()
			controller.destroy()
		}
	}
}
