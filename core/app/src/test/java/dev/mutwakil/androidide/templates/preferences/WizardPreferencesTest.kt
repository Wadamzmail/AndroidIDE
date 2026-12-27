package dev.mutwakil.androidide.templates.preferences

import android.app.Application
import android.content.Context
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.utils.Environment
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WizardPreferencesTest {
	private val context get() = RuntimeEnvironment.getApplication()
	private val home = "/data/data/app/files/home/AndroidIDEProjects"

	@Before
	fun setup() {
		Environment.AT_AIDEHOME_PROJECTS = File(home)
	}

	private fun saveAsBefore(path: String) =
		context.getSharedPreferences("atc_wizard_prefs", Context.MODE_PRIVATE).edit().putString("last_save_location", path).commit()

	@Test
	fun `the home folder an older version stored is not used`() {
		saveAsBefore(home)
		assertThat(WizardPreferences.getLastSaveLocation(context)).isNull()
	}

	@Test
	fun `another folder an older version stored is kept`() {
		saveAsBefore("/storage/emulated/0/Work")
		assertThat(WizardPreferences.getLastSaveLocation(context)).isEqualTo("/storage/emulated/0/Work")
	}

	@Test
	fun `a home folder chosen now is kept`() {
		WizardPreferences.setLastSaveLocation(context, home)
		assertThat(WizardPreferences.getLastSaveLocation(context)).isEqualTo(home)
	}
}
