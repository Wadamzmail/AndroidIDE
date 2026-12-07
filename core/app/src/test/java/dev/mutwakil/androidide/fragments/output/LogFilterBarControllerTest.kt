package dev.mutwakil.androidide.fragments.output

import android.app.Application
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import dev.mutwakil.androidide.databinding.LayoutLogFilterBarBinding
import dev.mutwakil.androidide.utils.ILogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit.MILLISECONDS

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class LogFilterBarControllerTest {
	private val scope = CoroutineScope(Dispatchers.Main.immediate)
	private val looper = shadowOf(Looper.getMainLooper())
	private val binding by lazy {
		val context = ContextThemeWrapper(
			RuntimeEnvironment.getApplication(),
			com.google.android.material.R.style.Theme_Material3_Light_NoActionBar,
		)
		LayoutLogFilterBarBinding.inflate(LayoutInflater.from(context))
	}

	@After
	fun cancelScope() {
		scope.cancel()
	}

	@Test
	fun `debounces rapid edits and keeps whitespace in the final filter`() {
		val applied = mutableListOf<Pair<Set<ILogger.Level>, String>>()
		LogFilterBarController(binding, scope, true, "initial", setOf(ILogger.Level.INFO)) { levels, text ->
			applied += levels to text
		}
		assertEquals("initial", binding.filterInput.text.toString())
		assertTrue(binding.chipLevelInfo.isChecked)
		assertFalse(binding.chipLevelError.isChecked)

		binding.filterInput.setText("comp")
		looper.idleFor(100, MILLISECONDS)
		binding.filterInput.setText(" compile ")
		looper.idleFor(249, MILLISECONDS)
		assertTrue(applied.isEmpty())

		looper.idleFor(1, MILLISECONDS)
		assertEquals(listOf(setOf(ILogger.Level.INFO) to " compile "), applied)
	}

	@Test
	fun `level changes apply immediately including when all levels are disabled`() {
		val applied = mutableListOf<Pair<Set<ILogger.Level>, String>>()
		LogFilterBarController(binding, scope, true, "warning", setOf(ILogger.Level.WARNING)) { levels, text ->
			applied += levels to text
		}

		binding.chipLevelError.isChecked = true
		binding.chipLevelWarning.isChecked = false
		binding.chipLevelError.isChecked = false

		assertEquals(
			listOf(
				setOf(ILogger.Level.WARNING, ILogger.Level.ERROR) to "warning",
				setOf(ILogger.Level.ERROR) to "warning",
				emptySet<ILogger.Level>() to "warning",
			),
			applied,
		)
	}

	@Test
	fun `build output hides severity controls and emits visibility changes when opened and closed`() {
		val visibility = mutableListOf<Boolean>()
		val filter = LogFilterBarController(
			binding,
			scope,
			showLevelChips = false,
			initialText = "",
			initialLevels = emptySet(),
			onVisibilityChanged = { visibility.add(it) },
			onFilterChanged = { _, _ -> },
		)

		assertEquals(View.GONE, binding.levelChipsScroll.visibility)
		filter.hide()
		assertFalse(filter.isVisible)
		filter.toggle()
		assertTrue(filter.isVisible)
		binding.closeFilterBar.performClick()
		assertFalse(filter.isVisible)
		assertEquals(listOf(false, true, false), visibility)
	}
}
