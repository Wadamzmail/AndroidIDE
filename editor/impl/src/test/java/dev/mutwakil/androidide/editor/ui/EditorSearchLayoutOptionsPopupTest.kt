package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.PopupWindow
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.editor.R
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import dev.mutwakil.androidide.resources.R as ResourcesR

/**
 * Requirement: Esc can close the find bar's options popup on its own, and closing the find bar
 * never leaves that popup floating over the editor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class EditorSearchLayoutOptionsPopupTest {
	private lateinit var layout: EditorSearchLayout

	@Before
	fun setUp() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		activity.setTheme(ResourcesR.style.Theme_AndroidIDE)
		layout = EditorSearchLayout(activity, IDEEditor(activity))
		activity.setContentView(layout)
		layout.beginSearchMode()
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun openOptionsPopup(): PopupWindow {
		layout.findViewById<View>(R.id.more_options).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		return shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.also { assertThat(it.isShowing).isTrue() }
	}

	@Test
	fun optionsPopupReportsShowing() {
		openOptionsPopup()

		assertThat(layout.isOptionsPopupShowing).isTrue()
	}

	@Test
	fun dismissOptionsPopupClosesOnlyThePopup() {
		val popup = openOptionsPopup()

		layout.dismissOptionsPopup()

		assertThat(popup.isShowing).isFalse()
		assertThat(layout.isOptionsPopupShowing).isFalse()
		assertThat(layout.isSearchModeActive()).isTrue()
	}

	@Test
	fun endingSearchModeClosesOptionsPopup() {
		val popup = openOptionsPopup()

		layout.endSearchMode()

		assertThat(popup.isShowing).isFalse()
		assertThat(layout.isOptionsPopupShowing).isFalse()
	}
}
