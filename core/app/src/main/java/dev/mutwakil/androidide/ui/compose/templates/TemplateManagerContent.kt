package dev.mutwakil.androidide.ui.compose.templates

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.activities.ExternalFileInstallActivity
import dev.mutwakil.androidide.repositories.TemplateArchive
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.viewmodels.TemplateManagerViewModel

/** The installed `.ait` files, and those in Downloads that can be installed. */
@Composable
fun TemplateManagerContent(
	activity: ComponentActivity,
	viewModel: TemplateManagerViewModel,
	modifier: Modifier = Modifier,
) {
	val archives by viewModel.archives.collectAsStateWithLifecycle()
	// The path, since a File cannot be saved.
	var uninstalling by rememberSaveable { mutableStateOf<String?>(null) }
	val lifecycleOwner = LocalLifecycleOwner.current

	LaunchedEffect(viewModel, lifecycleOwner) {
		// Installing happens in another activity, so the list is read again on every return.
		lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
			viewModel.refresh()
			viewModel.messages.collect { message ->
				val text = activity.getString(message.text, message.name)
				if (message.isError) activity.flashError(text) else activity.flashSuccess(text)
			}
		}
	}

	val shown = archives ?: return
	if (shown.isEmpty()) {
		NoTemplates(modifier.fillMaxSize())
	} else {
		LazyColumn(
			modifier = modifier.fillMaxSize().padding(16.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			items(shown, key = { it.file.path }) { archive ->
				TemplateArchiveCard(
					archive = archive,
					onInstall = { activity.startActivity(ExternalFileInstallActivity.intent(activity, Uri.fromFile(archive.file))) },
					onUninstall = { uninstalling = archive.file.path },
				)
			}
		}
	}

	shown.firstOrNull { it.isInstalled && it.file.path == uninstalling }?.let { archive ->
		AlertDialog(
			onDismissRequest = { uninstalling = null },
			title = { Text(stringResource(R.string.title_uninstall_template)) },
			text = {
				Text(
					stringResource(R.string.msg_uninstall_template_confirm, archive.file.nameWithoutExtension),
					modifier = Modifier.verticalScroll(rememberScrollState()),
				)
			},
			confirmButton = {
				TextButton(
					onClick = {
						uninstalling = null
						viewModel.uninstall(archive)
					},
				) { Text(stringResource(R.string.uninstall_plugin)) }
			},
			dismissButton = {
				TextButton(onClick = { uninstalling = null }) { Text(stringResource(android.R.string.cancel)) }
			},
		)
	}
}

@Composable
private fun TemplateArchiveCard(
	archive: TemplateArchive,
	onInstall: () -> Unit,
	onUninstall: () -> Unit,
) {
	Card(modifier = Modifier.fillMaxWidth()) {
		Row(
			modifier = Modifier.padding(16.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Column(modifier = Modifier.weight(1f)) {
				Text(archive.templates.joinToString { it.name }, style = MaterialTheme.typography.titleMedium)
				archive.templates
					.singleOrNull()
					?.meta
					?.description
					?.takeIf { it.isNotBlank() }
					?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
				Text(archive.file.name, style = MaterialTheme.typography.labelSmall)
				val (status, color) =
					when {
						archive.isFromPlugin -> R.string.template_from_plugin to R.color.success
						archive.isInstalled -> R.string.template_installed to R.color.success
						else -> R.string.template_in_downloads to R.color.warning
					}
				Text(stringResource(status), color = colorResource(color), style = MaterialTheme.typography.labelMedium)
			}
			if (archive.isInstalled) {
				TextButton(onClick = onUninstall) { Text(stringResource(R.string.uninstall_plugin)) }
			} else {
				TextButton(onClick = onInstall) { Text(stringResource(R.string.btn_install)) }
			}
		}
	}
}

@Composable
private fun NoTemplates(modifier: Modifier = Modifier) {
	Box(modifier = modifier.padding(16.dp), contentAlignment = Alignment.Center) {
		Column(horizontalAlignment = Alignment.CenterHorizontally) {
			Text(
				stringResource(R.string.no_templates_found),
				style = MaterialTheme.typography.headlineSmall,
				textAlign = TextAlign.Center,
			)
			Text(
				stringResource(R.string.no_templates_found_hint),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
				textAlign = TextAlign.Center,
			)
		}
	}
}
