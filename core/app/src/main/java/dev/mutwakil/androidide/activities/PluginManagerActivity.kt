package dev.mutwakil.androidide.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.Insets
import dev.mutwakil.androidide.app.EdgeToEdgeIDEActivity
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.ui.compose.ManagerScreen
import dev.mutwakil.androidide.ui.compose.theme.ManagerTheme
import dev.mutwakil.androidide.ui.models.PluginManagerUiEvent
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.slf4j.LoggerFactory

class PluginManagerActivity : EdgeToEdgeIDEActivity() {
	private val pluginViewModel: PluginManagerViewModel by viewModel()

	private var composeView: ComposeView? = null

	override fun bindLayout(): View = ComposeView(this).also { composeView = it }

	override fun onCreate(savedInstanceState: Bundle?) {
		try {
			super.onCreate(savedInstanceState)

			// Resolve the view model here so a failing plugin system is caught below instead of
			// crashing from inside the composition.
			val viewModel = pluginViewModel
			composeView?.setContent {
				ManagerTheme {
					ManagerScreen(activity = this, pluginViewModel = viewModel)
				}
			}

			if (savedInstanceState == null) handleViewIntent(intent)
		} catch (e: Exception) {
			log.error("Failed to open the plugin manager", e)
			flashError(getString(R.string.msg_plugin_manager_init_failed, e.message))
			finish()
		}
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		handleViewIntent(intent)
	}

	/** A `.cgp` opened from outside the app goes through the same confirmation as a picked file. */
	private fun handleViewIntent(intent: Intent) {
		if (intent.action != Intent.ACTION_VIEW) return
		val uri: Uri = intent.data ?: return
		pluginViewModel.onEvent(PluginManagerUiEvent.FileSelected(uri))
	}

	override fun onDestroy() {
		super.onDestroy()
		composeView = null
	}

	override fun onApplySystemBarInsets(insets: Insets) {
		composeView?.setPaddingRelative(insets.left, insets.top, insets.right, insets.bottom)
	}

	private companion object {
		private val log = LoggerFactory.getLogger(PluginManagerActivity::class.java)
	}
}
