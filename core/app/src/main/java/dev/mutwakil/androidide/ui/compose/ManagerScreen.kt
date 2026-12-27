package dev.mutwakil.androidide.ui.compose

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.ui.compose.plugins.PluginManagerContent
import dev.mutwakil.androidide.ui.models.PluginManagerUiEvent
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel

/**
 * Root screen of `PluginManagerActivity`: the list of installed plugins, an action that opens the
 * plugin download page and a button that picks a `.aip` file to install.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagerScreen(
	activity: ComponentActivity,
	pluginViewModel: PluginManagerViewModel,
	modifier: Modifier = Modifier,
) {
	val uiState by pluginViewModel.uiState.collectAsStateWithLifecycle()

	val filePickerLauncher =
		rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
			uri ?: return@rememberLauncherForActivityResult
			pluginViewModel.onEvent(PluginManagerUiEvent.FileSelected(uri))
		}

	Scaffold(
		modifier = modifier,
		contentWindowInsets = WindowInsets(0, 0, 0, 0),
		topBar = {
			TopAppBar(
				title = { Text(stringResource(R.string.title_plugin_manager)) },
				windowInsets = WindowInsets(0, 0, 0, 0),
				navigationIcon = {
					IconButton(onClick = { activity.onBackPressedDispatcher.onBackPressed() }) {
						Icon(
							painter = painterResource(R.drawable.ic_back),
							contentDescription = stringResource(R.string.cd_navigate_back),
						)
					}
				},
				actions = {
					// Hidden while offline: the page has no offline fallback.
					if (uiState.showDiscoverAddons) {
						IconButton(
							onClick = {
								val url = activity.getString(R.string.url_discover_addons)
								try {
									activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
								} catch (e: ActivityNotFoundException) {
									activity.flashError(url)
								}
							},
						) {
							Icon(
								painter = painterResource(R.drawable.ic_download),
								contentDescription = stringResource(R.string.action_discover_addons),
							)
						}
					}
				},
			)
		},
		floatingActionButton = {
			FloatingActionButton(
				onClick = {
					if (uiState.isInstalling) return@FloatingActionButton
					try {
						// .aip has no registered MIME type, so every provider mapping must stay reachable.
						filePickerLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
					} catch (e: ActivityNotFoundException) {
						activity.flashError(activity.getString(R.string.msg_no_file_manager))
					}
				},
			) {
				Icon(
					painter = painterResource(R.drawable.ic_add),
					contentDescription = stringResource(R.string.cd_add),
				)
			}
		},
	) { padding ->
		PluginManagerContent(
			activity = activity,
			viewModel = pluginViewModel,
			modifier = Modifier.padding(padding).fillMaxSize(),
		)
	}
}
