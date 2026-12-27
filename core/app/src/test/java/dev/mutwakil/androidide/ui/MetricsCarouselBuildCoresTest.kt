package dev.mutwakil.androidide.ui

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.databinding.LayoutMemUsageBinding
import dev.mutwakil.androidide.resources.R.string
import dev.mutwakil.androidide.utils.MemoryUsageWatcher
import dev.mutwakil.androidide.utils.MetricsAnnotationStore
import dev.mutwakil.androidide.utils.NetworkUsageWatcher
import dev.mutwakil.androidide.utils.PowerUsageWatcher
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The build core limit belongs to the power page alone, and goes when the strip is undocked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class MetricsCarouselBuildCoresTest {
	private val context: Context =
		ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_AndroidIDE)

	private val controller =
		MetricsCarouselController(
			memoryUsageWatcher = MemoryUsageWatcher(),
			networkUsageWatcher = NetworkUsageWatcher(uid = 10_000),
			powerUsageWatcher =
				PowerUsageWatcher(
					source = {
						PowerUsageWatcher.PowerReading(
							temperatureMilliCelsius = 30_000L,
							powerMicroWatts = 1_000_000L,
							thermalStatus = 0,
							battery = PowerUsageWatcher.BatteryState.UNKNOWN,
						)
					},
				),
			lineColorFor = { Color.BLUE },
			annotations = MetricsAnnotationStore(),
		)

	private val binding = LayoutMemUsageBinding.inflate(LayoutInflater.from(context)).also(controller::bind)

	@After
	fun tearDown() = controller.unbind()

	@Test
	fun `the power page offers the build core limit and the other pages do not`() {
		assertThat(binding.metricsBuildCores.isVisible).isFalse()

		showPowerPage()

		assertThat(binding.metricsTitle.text.toString()).isEqualTo(context.getString(string.metrics_title_power))
		assertThat(binding.metricsBuildCores.isVisible).isTrue()
		assertThat(binding.metricsBuildCores.isClickable).isTrue()
		assertThat(binding.metricsBuildCores.text.toString()).endsWith("of ${Runtime.getRuntime().availableProcessors()}")
	}

	@Test
	fun `undocking hides the limit and docking does not bring it back by itself`() {
		showPowerPage()

		binding.root.setUndocked(true)
		assertThat(binding.metricsBuildCores.isVisible).isFalse()

		binding.root.setUndocked(false)
		assertThat(binding.metricsBuildCores.isVisible).isFalse()
	}

	private fun showPowerPage() {
		binding.metricsNext.performClick()
		binding.metricsNext.performClick()
	}
}
