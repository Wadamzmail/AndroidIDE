package dev.mutwakil.androidide.ui.compose.plugins

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.parcelize.Parcelize
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.plugins.PluginMetadata
import dev.mutwakil.androidide.ui.models.PluginInstallSource
import dev.mutwakil.androidide.ui.models.PluginManagerUiEffect
import dev.mutwakil.androidide.ui.models.PluginManagerUiEvent
import dev.mutwakil.androidide.utils.DialogUtils
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("PluginManagerContent")

/**
 * Keyed on the plugin's id rather than holding a [dev.mutwakil.androidide.plugins.PluginInfo]
 * directly: `PluginInfo` isn't Parcelable, so an id is what makes this `rememberSaveable`-able
 * across rotation/tab-switch (`HorizontalPager` disposes the off-screen page's state) without
 * changing `plugin-api`'s public API surface. Resolved back to the live `PluginInfo` from
 * [dev.mutwakil.androidide.ui.models.PluginManagerUiState.plugins] at the point of use; an id with
 * no match (e.g. the plugin was uninstalled elsewhere) is treated as "nothing to show" rather than
 * rendered with stale data. [PluginMetadata] (already Parcelable) is kept inline for
 * [OverwriteConfirm.incomingMetadata], which describes a plugin not yet installed and so has no id
 * to look up.
 */
private sealed interface PluginManagerDialogState : Parcelable {
	@Parcelize
	data object None : PluginManagerDialogState

	@Parcelize
	data class InstallConfirm(
		val source: PluginInstallSource,
	) : PluginManagerDialogState

	@Parcelize
	data class OverwriteConfirm(
		val existingId: String,
		val incomingMetadata: PluginMetadata,
		val source: PluginInstallSource,
		val deleteSourceAfterInstall: Boolean,
	) : PluginManagerDialogState

	@Parcelize
	data class UninstallConfirm(
		val pluginId: String,
	) : PluginManagerDialogState

	@Parcelize
	data class Details(
		val pluginId: String,
	) : PluginManagerDialogState
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PluginManagerContent(
	activity: ComponentActivity,
	viewModel: PluginManagerViewModel,
	modifier: Modifier = Modifier,
) {
	val uiState by viewModel.uiState.collectAsStateWithLifecycle()
	var dialogState by rememberSaveable { mutableStateOf<PluginManagerDialogState>(PluginManagerDialogState.None) }
	val lifecycleOwner = LocalLifecycleOwner.current

	LaunchedEffect(viewModel, lifecycleOwner) {
		lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
			viewModel.uiEffect.collect { effect ->
				when (effect) {
					is PluginManagerUiEffect.ShowError -> {
						val message = activity.getString(effect.messageResId, *effect.formatArgs.toTypedArray())
						activity.flashError(message)
					}

					is PluginManagerUiEffect.ShowSuccess -> {
						activity.flashSuccess(activity.getString(effect.messageResId))
					}

					is PluginManagerUiEffect.ShowPluginDetails -> {
						dialogState = PluginManagerDialogState.Details(effect.plugin.metadata.id)
					}

					is PluginManagerUiEffect.ShowInstallConfirmation -> {
						dialogState = PluginManagerDialogState.InstallConfirm(effect.source)
					}

					is PluginManagerUiEffect.ShowUninstallConfirmation -> {
						dialogState = PluginManagerDialogState.UninstallConfirm(effect.plugin.metadata.id)
					}

					is PluginManagerUiEffect.ShowRestartPrompt -> {
						DialogUtils.showRestartPrompt(activity)
					}

					is PluginManagerUiEffect.ShowOverwriteConfirmation -> {
						dialogState =
							PluginManagerDialogState.OverwriteConfirm(
								existingId = effect.existing.metadata.id,
								incomingMetadata = effect.incomingMetadata,
								source = effect.source,
								deleteSourceAfterInstall = effect.deleteSourceAfterInstall,
							)
					}
				}
			}
		}
	}

	Box(
		modifier =
			modifier
				.fillMaxSize(),
	) {
		if (uiState.showEmptyState) {
			PluginManagerEmptyState(modifier = Modifier.fillMaxSize())
		} else {
			LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
				items(uiState.plugins, key = { it.metadata.id }) { plugin ->
					PluginListItem(
						plugin = plugin,
						onEnable = { viewModel.onEvent(PluginManagerUiEvent.EnablePlugin(plugin.metadata.id)) },
						onDisable = { viewModel.onEvent(PluginManagerUiEvent.DisablePlugin(plugin.metadata.id)) },
						onUninstall = { viewModel.onEvent(PluginManagerUiEvent.UninstallPlugin(plugin.metadata.id)) },
						onDetails = { viewModel.onEvent(PluginManagerUiEvent.ShowPluginDetails(plugin)) },
						modifier = Modifier.padding(bottom = 8.dp),
					)
				}
			}
		}
	}

	when (val dialog = dialogState) {
		is PluginManagerDialogState.None -> {}

		is PluginManagerDialogState.InstallConfirm -> {
			InstallConfirmationDialog(
				onConfirm = { deleteSource ->
					viewModel.onEvent(PluginManagerUiEvent.InstallPlugin(dialog.source, deleteSource))
					dialogState = PluginManagerDialogState.None
				},
				onDismiss = {
					// Declining a forwarded install must dispose of the temp copy
					// ExternalFileInstallActivity made for us; a user-picked PickedUri is left
					// untouched. CancelPendingInstall encapsulates that distinction.
					viewModel.onEvent(PluginManagerUiEvent.CancelPendingInstall(dialog.source))
					dialogState = PluginManagerDialogState.None
				},
			)
		}

		is PluginManagerDialogState.OverwriteConfirm -> {
			val existing = uiState.plugins.firstOrNull { it.metadata.id == dialog.existingId }
			if (existing != null) {
				OverwriteConfirmationDialog(
					existing = existing,
					incomingMetadata = dialog.incomingMetadata,
					onConfirm = {
						viewModel.onEvent(
							PluginManagerUiEvent.ConfirmOverwrite(dialog.source, dialog.deleteSourceAfterInstall),
						)
						dialogState = PluginManagerDialogState.None
					},
					onDismiss = { dialogState = PluginManagerDialogState.None },
				)
			}
		}

		is PluginManagerDialogState.UninstallConfirm -> {
			val plugin = uiState.plugins.firstOrNull { it.metadata.id == dialog.pluginId }
			if (plugin != null) {
				UninstallConfirmationDialog(
					plugin = plugin,
					onConfirm = {
						viewModel.confirmUninstallPlugin(plugin.metadata.id)
						dialogState = PluginManagerDialogState.None
					},
					onDismiss = { dialogState = PluginManagerDialogState.None },
				)
			}
		}

		is PluginManagerDialogState.Details -> {
			val plugin = uiState.plugins.firstOrNull { it.metadata.id == dialog.pluginId }
			if (plugin != null) {
				PluginDetailsDialog(
					plugin = plugin,
					onDismiss = { dialogState = PluginManagerDialogState.None },
				)
			}
		}
	}
}

@Composable
private fun PluginManagerEmptyState(modifier: Modifier = Modifier) {
	Box(modifier = modifier, contentAlignment = Alignment.Center) {
		Column(horizontalAlignment = Alignment.CenterHorizontally) {
			Icon(
				painter = painterResource(R.drawable.ic_package),
				contentDescription = null,
				modifier =
					Modifier
						.size(64.dp)
						.padding(bottom = 16.dp),
			)
			Text(stringResource(R.string.no_plugins_installed), style = MaterialTheme.typography.headlineSmall)
			Text(
				stringResource(R.string.no_plugins_installed_hint),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
	}
}
