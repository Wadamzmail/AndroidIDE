package dev.mutwakil.androidide.ui.compose

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.activities.ExternalFileInstallActivity
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.templates.impl.zip.AitFormat
import dev.mutwakil.androidide.ui.compose.plugins.PluginManagerContent
import dev.mutwakil.androidide.ui.compose.templates.TemplateManagerContent
import dev.mutwakil.androidide.ui.models.PluginManagerUiEvent
import dev.mutwakil.androidide.utils.UriFileImporter
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel
import dev.mutwakil.androidide.viewmodels.TemplateManagerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAB_PLUGINS = 0
private const val TAB_TEMPLATES = 1
private val TABS = listOf(R.string.tab_plugins, R.string.tab_templates)

/**
 * Root screen of `PluginManagerActivity`: a tab of plugins and one of templates, an action that opens
 * the download page and a button that picks a `.aip` or `.ait` file to install.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagerScreen(
	activity: ComponentActivity,
	pluginViewModel: PluginManagerViewModel,
	templateViewModel: TemplateManagerViewModel,
	modifier: Modifier = Modifier,
) {
	val uiState by pluginViewModel.uiState.collectAsStateWithLifecycle()
	val pagerState = rememberPagerState(pageCount = { TABS.size })
	val scope = rememberCoroutineScope()

	val filePickerLauncher =
		rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
			uri ?: return@rememberLauncherForActivityResult
			scope.launch {
				val name = withContext(Dispatchers.IO) { UriFileImporter.getDisplayName(activity.contentResolver, uri) }.orEmpty()
				if (name.endsWith(".${AitFormat.EXTENSION}", ignoreCase = true)) {
					pagerState.scrollToPage(TAB_TEMPLATES)
					activity.startActivity(ExternalFileInstallActivity.intent(activity, uri))
				} else {
					// First, because only the page that shows can ask for the confirmation.
					pagerState.scrollToPage(TAB_PLUGINS)
					pluginViewModel.onEvent(PluginManagerUiEvent.FileSelected(uri))
				}
			}
		}

	Scaffold(
		modifier = modifier,
		contentWindowInsets = WindowInsets(0, 0, 0, 0),
		topBar = {
			TopAppBar(
				title = { Text(stringResource(R.string.addons_manager_title)) },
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
						// .aip and .ait have no registered MIME type, so every provider mapping must stay reachable.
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
		Column(modifier = Modifier.padding(padding).fillMaxSize()) {
			TabRow(selectedTabIndex = pagerState.currentPage) {
				TABS.forEachIndexed { index, title ->
					Tab(
						selected = pagerState.currentPage == index,
						onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
						text = { Text(stringResource(title)) },
					)
				}
			}
			HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
				if (page == TAB_PLUGINS) {
					PluginManagerContent(activity = activity, viewModel = pluginViewModel, modifier = Modifier.fillMaxSize())
				} else {
					TemplateManagerContent(activity = activity, viewModel = templateViewModel, modifier = Modifier.fillMaxSize())
				}
			}
		}
	}
}
