package dev.mutwakil.androidide.plugins.manager.services

import android.app.Activity
import androidx.fragment.app.Fragment
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.plugins.PluginContext
import dev.mutwakil.androidide.plugins.extensions.EditorTabExtension
import dev.mutwakil.androidide.plugins.extensions.EditorTabItem
import dev.mutwakil.androidide.plugins.manager.core.fakePlugin
import dev.mutwakil.androidide.plugins.manager.core.forgetPluginManager
import dev.mutwakil.androidide.plugins.manager.core.pluginManager
import dev.mutwakil.androidide.plugins.manager.ui.PluginEditorTabManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdeEditorTabServiceImplTest {
	/** The service finds the editor by this name, and calls the method by reflection. */
	class EditorHandlerActivity : Activity() {
		var selected: String? = null

		@Suppress("unused")
		fun selectPluginTabById(tabId: String): Boolean {
			selected = tabId
			return true
		}
	}

	@After
	fun tearDown() {
		PluginEditorTabManager.getInstance().clear()
		forgetPluginManager()
	}

	@Test
	fun `a plugin opens its tab though nothing has listed the tabs before`() {
		val pluginsDir = File(RuntimeEnvironment.getApplication().filesDir, "plugins")
		fakePlugin(File(pluginsDir, "tabs-0123456789012345.aip"), "tabs", TabPlugin::class.java.name)
		runBlocking { pluginManager().loadPlugins() }
		val editor = Robolectric.buildActivity(EditorHandlerActivity::class.java).get()
		val service = IdeEditorTabServiceImpl { editor }

		assertThat(service.selectPluginTab("tab")).isTrue()
		assertThat(editor.selected).isEqualTo("tab")
		assertThat(service.selectPluginTab("other")).isFalse()
	}
}

class TabPlugin : EditorTabExtension {
	override fun initialize(context: PluginContext) = true

	override fun activate() = true

	override fun deactivate() = true

	override fun dispose() = Unit

	override fun getMainEditorTabs() = listOf(EditorTabItem(id = "tab", title = "Tab", fragmentFactory = { Fragment() }))
}
