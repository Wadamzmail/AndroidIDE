package dev.mutwakil.androidide.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.resources.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class EditorBottomSheetOffsetTest {
	private val activity =
		Robolectric
			.buildActivity(AppCompatActivity::class.java)
			.also { it.get().setTheme(R.style.Theme_AndroidIDE) }
			.setup()
			.get()

	@Test
	fun `the expanded sheet is right below the toolbar, also after the system bars moved it`() {
		val toolbar = View(activity)
		val appBar =
			LinearLayout(activity).apply {
				orientation = LinearLayout.VERTICAL
				addView(toolbar, MATCH_PARENT, TOOLBAR)
				addView(View(activity), MATCH_PARENT, 40)
			}
		val sheet = EditorBottomSheet(activity)
		val behavior = BottomSheetBehavior<EditorBottomSheet>(activity, null)
		activity.setContentView(
			CoordinatorLayout(activity).apply {
				addView(appBar, MATCH_PARENT, CoordinatorLayout.LayoutParams.WRAP_CONTENT)
				addView(sheet, CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).also { it.behavior = behavior })
			},
		)
		sheet.setOffsetAnchor(toolbar)
		idle()
		behavior.state = BottomSheetBehavior.STATE_EXPANDED
		idle()
		assertThat(sheet.top).isEqualTo(TOOLBAR)

		// While it is open
		appBar.setPadding(0, STATUS_BAR, 0, 0)
		idle()
		assertThat(sheet.top).isEqualTo(STATUS_BAR + TOOLBAR)
		assertThat(sheet.binding.root.paddingBottom).isEqualTo(STATUS_BAR + TOOLBAR)
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private companion object {
		const val TOOLBAR = 56
		const val STATUS_BAR = 24
	}
}
