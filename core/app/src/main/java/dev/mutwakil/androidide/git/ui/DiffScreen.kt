package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.DiffRow
import dev.mutwakil.androidide.git.DiffRows
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.DiffLine
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiffScreen(
	dialog: GitDialog.Diff,
	viewModel: GitViewModel,
	host: GitHost,
	onDismiss: () -> Unit,
) {
	val request = dialog.request
	val state by dialog.state.collectAsStateWithLifecycle()
	val index = state.index
	val change = request.changes[index]
	val result = state.diff
	val rows =
		remember(result, state.sideBySide) {
			result?.getOrNull()?.let { if (state.sideBySide) DiffRows.sideBySide(it) else DiffRows.unified(it) }.orEmpty()
		}
	val starts = remember(rows) { DiffRows.changeStarts(rows) }
	val list = rememberLazyListState()
	val scope = rememberCoroutineScope()
	LaunchedEffect(index) { list.scrollToItem(0) }

	GitScreen(change.path.substringAfterLast('/'), onDismiss, actions = {
		ToolButton(GitIcons.Edit, stringResource(R.string.git_jump_to_source), enabled = change.type != ChangeType.DELETED) {
			viewModel.fileOf(change.path)?.let {
				onDismiss()
				host.openFile(it)
			}
		}
	}) {
		// The buttons for the files go to a line of their own if the texts are large
		FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				ToolButton(GitIcons.Up, stringResource(R.string.git_previous_change), enabled = starts.isNotEmpty()) {
					starts.lastOrNull { it < list.firstVisibleItemIndex }?.let { scope.launch { list.animateScrollToItem(it) } }
				}
				ToolButton(GitIcons.Down, stringResource(R.string.git_next_change), enabled = starts.isNotEmpty()) {
					starts.firstOrNull { it > list.firstVisibleItemIndex }?.let { scope.launch { list.animateScrollToItem(it) } }
				}
				VerticalLine()
				ToolButton(GitIcons.Diff, stringResource(R.string.git_side_by_side), selected = state.sideBySide) {
					viewModel.changeDiff(dialog) { it.copy(sideBySide = !it.sideBySide) }
				}
				ToolButton(GitIcons.ExpandAll, stringResource(R.string.git_whole_file), selected = state.wholeFile) {
					viewModel.changeDiff(dialog) { it.copy(wholeFile = !it.wholeFile) }
				}
				ToolButton(GitIcons.Filter, stringResource(R.string.git_ignore_whitespace), selected = state.ignoreWhitespace) {
					viewModel.changeDiff(dialog) { it.copy(ignoreWhitespace = !it.ignoreWhitespace) }
				}
			}
			if (request.changes.size > 1) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					Label("${index + 1}/${request.changes.size}", style = GitTheme.small)
					ToolButton(GitIcons.ChevronUp, stringResource(R.string.git_previous_file), enabled = index > 0) {
						viewModel.changeDiff(dialog) { it.copy(index = (it.index - 1).coerceAtLeast(0)) }
					}
					ToolButton(GitIcons.ChevronDown, stringResource(R.string.git_next_file), enabled = index < request.changes.lastIndex) {
						viewModel.changeDiff(dialog) { it.copy(index = (it.index + 1).coerceAtMost(request.changes.lastIndex)) }
					}
				}
			}
		}
		HorizontalLine()
		val error = result?.exceptionOrNull()
		when {
			result == null -> ProgressBar(null, Modifier.fillMaxWidth())

			error != null -> CenteredText(viewModel.describe(error).get(LocalContext.current), Modifier.fillMaxSize())

			result.getOrThrow().isBinary -> CenteredText(stringResource(R.string.git_binary_file), Modifier.fillMaxSize())

			rows.isEmpty() -> CenteredText(stringResource(R.string.git_same_contents), Modifier.fillMaxSize())

			else -> SelectionContainer(Modifier.background(GitTheme.colors.content)) {
				LeftToRight {
					LazyColumn(Modifier.fillMaxSize(), list) {
						items(rows) { DiffRowContent(it) }
					}
				}
			}
		}
	}
}

@Composable
private fun DiffRowContent(row: DiffRow) {
	when (row) {
		DiffRow.Gap -> {
			Box(Modifier.fillMaxWidth().height(12.dp).background(GitTheme.colors.background), contentAlignment = Alignment.Center) { HorizontalLine() }
		}

		is DiffRow.Single -> {
			Row(Modifier.fillMaxWidth().background(background(row)).height(IntrinsicSize.Min)) {
				LineNumber(row.line.oldNumber)
				LineNumber(row.line.newNumber)
				Text(textOf(row), Modifier.weight(1f).padding(horizontal = 6.dp), style = GitTheme.code)
			}
		}

		is DiffRow.Sides -> {
			Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
				Side(row.old, row.old?.line?.oldNumber, Modifier.weight(1f))
				Box(Modifier.widthIn(min = 1.dp).fillMaxHeight().background(GitTheme.colors.separator))
				Side(row.new, row.new?.line?.newNumber, Modifier.weight(1f))
			}
		}
	}
}

@Composable
private fun Side(
	row: DiffRow.Single?,
	number: Int?,
	modifier: Modifier,
) {
	Row(modifier.fillMaxHeight().background(if (row == null) GitTheme.colors.background else background(row))) {
		if (row == null) return@Row
		LineNumber(number)
		Text(textOf(row), Modifier.weight(1f).padding(horizontal = 4.dp), style = GitTheme.code)
	}
}

@Composable
private fun LineNumber(number: Int?) {
	Text(
		number?.toString().orEmpty(),
		Modifier.widthIn(min = 30.dp).padding(start = 4.dp),
		style = GitTheme.code,
		color = GitTheme.colors.lineNumber,
		textAlign = TextAlign.End,
		maxLines = 1,
	)
}

@Composable
private fun background(row: DiffRow.Single): Color {
	val colors = GitTheme.colors
	return when {
		row.line.kind == DiffLine.Kind.CONTEXT -> Color.Transparent
		row.isModified -> colors.diffModified
		row.line.kind == DiffLine.Kind.ADDED -> colors.diffAdded
		else -> colors.diffDeleted
	}
}

@Composable
private fun textOf(row: DiffRow.Single) =
	buildAnnotatedString {
		append(row.line.text.replace("\t", "    "))
		val changed = row.line.changed ?: return@buildAnnotatedString
		// Tabs before the changed part take more room now
		val before = row.line.text.take(changed.first).count { it == '\t' } * 3
		val inside = row.line.text.substring(changed).count { it == '\t' } * 3
		addStyle(SpanStyle(background = GitTheme.colors.diffModifiedStrong), changed.first + before, changed.last + 1 + before + inside)
	}
