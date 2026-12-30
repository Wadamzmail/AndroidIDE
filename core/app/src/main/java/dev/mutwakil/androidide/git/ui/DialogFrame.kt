package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.mutwakil.androidide.R

/** A dialog of the size of its content, with its buttons at the end as in Android Studio. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GitDialogFrame(
	title: String,
	onDismiss: () -> Unit,
	confirm: String?,
	onConfirm: () -> Unit,
	canConfirm: Boolean = true,
	dismiss: String? = stringResource(android.R.string.cancel),
	buttons: @Composable () -> Unit = {},
	content: @Composable ColumnScope.() -> Unit,
) {
	Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
		val shape = RoundedCornerShape(12.dp)
		val colors = GitTheme.colors
		Column(
			Modifier
				.imePadding()
				.padding(16.dp)
				.widthIn(max = 520.dp)
				.fillMaxWidth()
				.clip(shape)
				.background(colors.background)
				.border(1.dp, colors.border, shape),
		) {
			Label(title, Modifier.padding(16.dp), GitTheme.title, maxLines = 2)
			Column(
				Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
				verticalArrangement = Arrangement.spacedBy(10.dp),
				content = content,
			)
			FlowRow(
				Modifier.fillMaxWidth().padding(16.dp),
				horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
				verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				buttons()
				if (dismiss != null) GitButton(dismiss, onClick = onDismiss)
				if (confirm != null) GitButton(confirm, primary = true, enabled = canConfirm, onClick = onConfirm)
			}
		}
	}
}

/** A dialog that fills the screen, for what is a window of its own in Android Studio. */
@Composable
fun GitScreen(
	title: String,
	onDismiss: () -> Unit,
	actions: @Composable RowScope.() -> Unit = {},
	content: @Composable ColumnScope.() -> Unit,
) {
	Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
		Box(Modifier.fillMaxSize().background(GitTheme.colors.background).safeDrawingPadding()) {
			Column(Modifier.fillMaxSize()) {
				Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
					ToolButton(GitIcons.Close, stringResource(R.string.git_close), onClick = onDismiss)
					Label(title, Modifier.weight(1f).padding(horizontal = 8.dp), GitTheme.title)
					actions()
				}
				HorizontalLine()
				content()
			}
		}
	}
}

/** A name before the field that it is of. */
@Composable
fun Field(
	name: String,
	content: @Composable () -> Unit,
) {
	Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
		Label(name, style = GitTheme.small)
		content()
	}
}

/** Lets the user find one of many values, or type another one if [allowsOther]. */
@Composable
fun ChooserDialog(
	title: String,
	values: suspend () -> List<String>,
	onDismiss: () -> Unit,
	allowsOther: Boolean = false,
	placeholder: String = stringResource(R.string.git_search),
	onChoose: (String) -> Unit,
) {
	var text by remember { mutableStateOf("") }
	val all by produceState(emptyList<String>()) { value = values() }
	val shown = remember(all, text) { all.filter { it.contains(text.trim(), ignoreCase = true) } }
	val focus = remember { FocusRequester() }

	fun choose(value: String) {
		onDismiss()
		onChoose(value)
	}
	GitDialogFrame(
		title = title,
		onDismiss = onDismiss,
		confirm = if (allowsOther) stringResource(android.R.string.ok) else null,
		onConfirm = { choose(text.trim()) },
		canConfirm = text.isNotBlank(),
	) {
		TextInput(
			text,
			{ text = it },
			Modifier.fillMaxWidth().focusRequester(focus),
			placeholder,
			icon = GitIcons.Search,
			imeAction = ImeAction.Done,
			onImeAction = {
				val value = if (allowsOther) text.trim() else shown.firstOrNull().orEmpty()
				if (value.isNotEmpty()) choose(value)
			},
		)
		LaunchedEffect(Unit) { focus.requestFocus() }
		LazyColumn(Modifier.heightIn(max = 320.dp)) {
			items(shown) { value ->
				SelectableRow(Modifier.heightIn(min = 40.dp), onClick = { choose(value) }) { Label(value, Modifier.padding(horizontal = 8.dp)) }
			}
		}
	}
}

/** Asks for the message of a commit. */
@Composable
fun MessageDialog(
	title: String,
	message: String,
	onDismiss: () -> Unit,
	onConfirm: (String) -> Unit,
) {
	var text by rememberSaveable { mutableStateOf(message) }
	GitDialogFrame(title, onDismiss, stringResource(android.R.string.ok), { onConfirm(text.trim()) }, canConfirm = text.isNotBlank()) {
		TextInput(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 300.dp), singleLine = false)
	}
}
