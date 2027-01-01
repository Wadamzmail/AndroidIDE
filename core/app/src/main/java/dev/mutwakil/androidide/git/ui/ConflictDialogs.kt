package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.ConflictFile
import dev.mutwakil.androidide.git.core.GitWorkTree.ConflictSide
import dev.mutwakil.androidide.git.core.models.GitOperationState
import kotlinx.coroutines.flow.update

/**
 * The side of a conflict that has the changes of the user. A rebase puts them on top of the other branch, so
 * to git they are "theirs" then.
 */
private fun yoursIn(state: GitUiState): ConflictSide =
	if (state.status.state == GitOperationState.REBASING) ConflictSide.THEIRS else ConflictSide.OURS

private fun ConflictSide.other() = if (this == ConflictSide.OURS) ConflictSide.THEIRS else ConflictSide.OURS

/** The files with conflicts, and ways to resolve each of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConflictsDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	host: GitHost,
	onDismiss: () -> Unit,
) {
	val conflicted = state.status.conflicted
	var selected by remember { mutableStateOf<String?>(null) }
	val current = conflicted.firstOrNull { it.path == selected } ?: conflicted.firstOrNull()
	val yours = yoursIn(state)

	GitDialogFrame(
		title = stringResource(R.string.git_conflicts),
		onDismiss = onDismiss,
		confirm = if (conflicted.isEmpty()) stringResource(R.string.git_continue) else null,
		onConfirm = {
			onDismiss()
			viewModel.continueOperation()
		},
		canConfirm = state.status.state != GitOperationState.NONE,
		dismiss = stringResource(R.string.git_close),
	) {
		if (current == null) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Icon(GitIcons.StatusSuccess)
				Label(stringResource(R.string.git_all_resolved), Modifier.padding(start = 8.dp), maxLines = 3)
			}
			return@GitDialogFrame
		}
		LazyColumn(Modifier.heightIn(max = 260.dp)) {
			itemsIndexed(conflicted, key = { _, it -> it.path }) { _, change ->
				SelectableRow(RowModifier, selected = change.path == current.path, onClick = { selected = change.path }) {
					Spacer(Modifier.width(8.dp))
					Icon(iconOf(change.path))
					Label(change.path.substringAfterLast('/'), Modifier.padding(horizontal = 6.dp), color = GitTheme.colors.conflict)
					Label(change.path.substringBeforeLast('/', ""), Modifier.weight(1f), GitTheme.small)
				}
			}
		}
		FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			GitButton(stringResource(R.string.git_merge_dialog), primary = true) { viewModel.open(GitDialog.MergeEditor(current.path)) }
			GitButton(stringResource(R.string.git_accept_yours)) { viewModel.resolveWith(listOf(current.path), yours) }
			GitButton(stringResource(R.string.git_accept_theirs)) { viewModel.resolveWith(listOf(current.path), yours.other()) }
			GitButton(stringResource(R.string.git_open_in_editor)) {
				onDismiss()
				viewModel.fileOf(current.path)?.let(host::openFile)
			}
		}
	}
}

/** Goes through the conflicts of a file, where the user takes one side, the other or both for each. */
@Composable
fun MergeEditor(
	dialog: GitDialog.MergeEditor,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	val path = dialog.path
	val merge by dialog.state.collectAsStateWithLifecycle()
	val task by viewModel.task.collectAsStateWithLifecycle()
	val conflicts = merge.conflicts
	val choices = merge.choices
	val yours = yoursIn(state)

	GitScreen(path.substringAfterLast('/'), onDismiss, actions = {
		GitButton(stringResource(R.string.git_apply), primary = true, enabled = merge.isResolved && task == null) { viewModel.resolve(dialog) }
	}) {
		val loaded = merge.file
		if (loaded == null) {
			ProgressBar(null, Modifier.fillMaxWidth())
			return@GitScreen
		}
		loaded.exceptionOrNull()?.let { error ->
			CenteredText(viewModel.describe(error).get(LocalContext.current), Modifier.fillMaxSize()) {
				GitButton(stringResource(R.string.retry)) { viewModel.loadConflicts(dialog) }
			}
			return@GitScreen
		}
		val file = loaded.getOrNull()
		if (file == null || conflicts.isEmpty()) {
			// A file that one side deleted, or a binary one
			CenteredText(stringResource(R.string.git_no_conflict_markers), Modifier.fillMaxSize()) {
				GitButton(stringResource(R.string.git_accept_yours)) {
					viewModel.resolveWith(listOf(path), yours)
					onDismiss()
				}
				GitButton(stringResource(R.string.git_accept_theirs)) {
					viewModel.resolveWith(listOf(path), yours.other())
					onDismiss()
				}
				GitButton(stringResource(R.string.mark_as_resolved)) {
					viewModel.markResolved(listOf(path))
					onDismiss()
				}
			}
			return@GitScreen
		}
		Label(
			stringResource(R.string.git_conflicts_resolved, choices.size, conflicts.size),
			Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
			GitTheme.small,
		)
		HorizontalLine()
		LazyColumn(Modifier.fillMaxSize().background(GitTheme.colors.content)) {
			itemsIndexed(file.parts) { index, part ->
				when (part) {
					is ConflictFile.Text -> {
						Code(excerpt(part.lines, index == 0, index == file.parts.lastIndex), Modifier.padding(vertical = 2.dp))
					}

					is ConflictFile.Conflict -> {
						val number = file.parts.take(index).count { it is ConflictFile.Conflict }
						ConflictRow(part, yours, choices[number]) { sides -> dialog.state.update { it.copy(choices = it.choices + (number to sides)) } }
					}
				}
			}
		}
	}
}

/** Code starts at the left in every language, and what is around it does not. */
@Composable
private fun Code(
	text: String,
	modifier: Modifier = Modifier,
	color: Color = GitTheme.colors.foreground,
) = LeftToRight {
	Text(text, modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), style = GitTheme.code, color = color)
}

/** The lines next to the conflicts. Those in between tell nothing about them. */
private fun excerpt(
	lines: List<String>,
	isFirst: Boolean,
	isLast: Boolean,
): String {
	val shown = 4
	if (lines.size <= shown * 2) return lines.joinToString("\n")
	val before = if (isFirst) emptyList() else lines.take(shown)
	val after = if (isLast) emptyList() else lines.takeLast(shown)
	return (before + "⋯" + after).joinToString("\n")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConflictRow(
	conflict: ConflictFile.Conflict,
	yours: ConflictSide,
	choice: List<ConflictSide>?,
	onChoose: (List<ConflictSide>) -> Unit,
) {
	val colors = GitTheme.colors
	val theirs = yours.other()
	Column(Modifier.fillMaxWidth().background(colors.background).padding(vertical = 6.dp)) {
		for (side in listOf(yours, theirs)) {
			val lines = if (side == ConflictSide.OURS) conflict.ours else conflict.theirs
			val label = if (side == ConflictSide.OURS) conflict.oursLabel else conflict.theirsLabel
			val background =
				when {
					choice == null -> if (side == yours) colors.diffModified else colors.diffAdded
					side in choice -> colors.diffAdded
					else -> Color.Transparent
				}
			Label(
				"${stringResource(if (side == yours) R.string.git_yours else R.string.git_theirs)}  $label",
				Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
				GitTheme.small,
			)
			Code(
				lines.joinToString("\n").ifEmpty { stringResource(R.string.git_nothing) },
				Modifier.background(background),
				color = if (lines.isEmpty() || (choice != null && side !in choice)) colors.disabled else colors.foreground,
			)
		}
		FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
			Link(stringResource(R.string.git_accept_yours)) { onChoose(listOf(yours)) }
			Link(stringResource(R.string.git_accept_theirs)) { onChoose(listOf(theirs)) }
			Link(stringResource(R.string.git_accept_both)) { onChoose(listOf(yours, theirs)) }
			Link(stringResource(R.string.git_accept_none)) { onChoose(emptyList()) }
		}
	}
}
