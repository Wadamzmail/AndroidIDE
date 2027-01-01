package dev.mutwakil.androidide.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.updateLayoutParams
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
	fun `the sheet is never above what is at the top, whatever changes while it is open`() {
		val toolbar = View(activity)
		val progress = View(activity).apply { visibility = View.GONE }
		val appBar =
			LinearLayout(activity).apply {
				orientation = LinearLayout.VERTICAL
				addView(toolbar, MATCH_PARENT, TOOLBAR)
				addView(progress, MATCH_PARENT, PROGRESS)
				addView(View(activity), MATCH_PARENT, 40)
			}
		val sheet = EditorBottomSheet(activity)
		val behavior = BottomSheetBehavior<EditorBottomSheet>(activity, null)
		val container =
			CoordinatorLayout(activity).apply {
				addView(appBar, MATCH_PARENT, CoordinatorLayout.LayoutParams.WRAP_CONTENT)
				addView(sheet, CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).also { it.behavior = behavior })
			}
		activity.setContentView(FrameLayout(activity).apply { addView(container, MATCH_PARENT, MATCH_PARENT) })
		sheet.setOffsetAnchors(toolbar, progress)
		idle()
		behavior.state = BottomSheetBehavior.STATE_EXPANDED
		idle()
		assertThat(sheet.top).isEqualTo(TOOLBAR)

		// The status bar
		appBar.setPadding(0, STATUS_BAR, 0, 0)
		idle()
		assertThat(sheet.top).isEqualTo(STATUS_BAR + TOOLBAR)
		assertThat(sheet.binding.root.paddingBottom).isEqualTo(STATUS_BAR + TOOLBAR)

		// A build
		progress.visibility = View.VISIBLE
		idle()
		val lowest = STATUS_BAR + TOOLBAR + PROGRESS
		assertThat(sheet.top).isEqualTo(lowest)

		// The keyboard, in a window so low that half of it is above that
		container.updateLayoutParams { height = lowest + 30 }
		idle()
		assertThat(sheet.top).isEqualTo(lowest)
		behavior.state = BottomSheetBehavior.STATE_HALF_EXPANDED
		idle()
		assertThat(sheet.top).isAtLeast(lowest)

		container.updateLayoutParams { height = MATCH_PARENT }
		progress.visibility = View.GONE
		idle()
		assertThat(sheet.top).isEqualTo(container.height / 2)
		behavior.state = BottomSheetBehavior.STATE_EXPANDED
		idle()
		assertThat(sheet.top).isEqualTo(STATUS_BAR + TOOLBAR)
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private companion object {
		const val TOOLBAR = 56
		const val STATUS_BAR = 24
		const val PROGRESS = 4
	}
}
