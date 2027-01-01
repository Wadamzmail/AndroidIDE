package dev.mutwakil.androidide.git.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.ChangeTree
import dev.mutwakil.androidide.git.ConsoleLine
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitStash
import dev.mutwakil.androidide.git.core.models.GitVersion
import java.util.Date

@Composable
fun StashTab(
	viewModel: GitViewModel,
	state: GitUiState,
	modifier: Modifier = Modifier,
) {
	var openKey by rememberSaveable { mutableStateOf<String?>(null) }
	// The same stash can be in the list twice. They are counted from the oldest, as a new one comes first
	val stashes =
		remember(state.stashes) {
			val counts = HashMap<String, Int>()
			state.stashes.reversed().map { "${it.hash}#${counts.merge(it.hash, 1, Int::plus)}" to it }.reversed()
		}
	val open = stashes.firstOrNull { (key, _) -> key == openKey }?.second
	val isIdle = state.status.state == GitOperationState.NONE
	Column(modifier) {
		Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
			ToolButton(
				GitIcons.Add,
				stringResource(R.string.git_stash_changes),
				enabled = state.status.run { changes.isNotEmpty() || untracked.isNotEmpty() },
			) { viewModel.open(GitDialog.Stash) }
			ToolButton(GitIcons.Unshelve, stringResource(R.string.git_stash_pop), enabled = open != null && isIdle) {
				open?.let { viewModel.applyStash(it, drop = true) }
			}
			ToolButton(GitIcons.Remove, stringResource(R.string.git_stash_drop), enabled = open != null) { open?.let(viewModel::dropStash) }
			ToolButton(GitIcons.Delete, stringResource(R.string.git_stash_clear), enabled = state.stashes.isNotEmpty()) { viewModel.clearStashes() }
		}
		HorizontalLine()
		if (state.stashes.isEmpty()) {
			CenteredText(stringResource(R.string.git_no_stashes), Modifier.fillMaxSize())
			return@Column
		}
		LazyColumn(Modifier.fillMaxSize()) {
			for ((key, stash) in stashes) {
				item(key = key) {
					StashRow(viewModel, stash, isOpen = key == openKey, isIdle) { openKey = if (key == openKey) null else key }
				}
				if (key == openKey) item(key = "files:$key") { StashedFiles(viewModel, stash) }
			}
		}
	}
}

@Composable
private fun StashRow(
	viewModel: GitViewModel,
	stash: GitStash,
	isOpen: Boolean,
	isIdle: Boolean,
	onClick: () -> Unit,
) {
	var menu by remember { mutableStateOf(false) }
	val resources = LocalResources.current
	Box {
		SelectableRow(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp), selected = isOpen, onLongClick = { menu = true }, onClick = onClick) {
			Icon(if (isOpen) GitIcons.ChevronDown else GitIcons.ChevronRight)
			Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
				Label(stash.message, maxLines = 2)
				Label("stash@{${stash.index}}  ${shortDate(stash.timestamp)}", style = GitTheme.small)
			}
		}
		Menu(menu, { menu = false }) {
			listOf(
				MenuItem.Action(resources.getString(R.string.git_stash_pop), GitIcons.Unshelve, isIdle) { viewModel.applyStash(stash, drop = true) },
				MenuItem.Action(resources.getString(R.string.git_stash_apply), enabled = isIdle) { viewModel.applyStash(stash, drop = false) },
				MenuItem.Action(resources.getString(R.string.git_stash_drop), GitIcons.Delete) { viewModel.dropStash(stash) },
			)
		}
	}
}

@Composable
private fun StashedFiles(
	viewModel: GitViewModel,
	stash: GitStash,
) {
	Loaded(stash.hash, viewModel, { history.parentOf(stash.hash) to stashes.changes(stash) }, isScreen = false) { (parent, changes) ->
		Column {
			for (row in ChangeTree.filesOf(stash.hash, changes, byDirectory = false, emptySet(), depth = 1)) {
				SelectableRow(
					RowModifier,
					onClick = {
						val index = changes.indexOf(row.change)
						viewModel.open(GitDialog.Diff(DiffRequest(stash.message, changes, index, parent, GitVersion.Stash(stash.hash))))
					},
				) {
					Spacer(Modifier.width(20.dp))
					ChangeRowContent(row, showDirectory = true) {}
				}
			}
		}
	}
}

/** The commands that were run, with what came of them. */
@Composable
fun ConsoleTab(
	viewModel: GitViewModel,
	host: GitHost,
	modifier: Modifier = Modifier,
) {
	val lines by viewModel.console.collectAsStateWithLifecycle()
	val list = rememberLazyListState()
	val colors = GitTheme.colors
	LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
	Column(modifier) {
		Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
			ToolButton(GitIcons.Copy, stringResource(R.string.copy), enabled = lines.isNotEmpty()) { host.copy(lines.joinToString("\n") { it.text }) }
			ToolButton(GitIcons.Delete, stringResource(R.string.git_clear), enabled = lines.isNotEmpty()) { viewModel.clearConsole() }
		}
		HorizontalLine()
		SelectionContainer(Modifier.fillMaxSize().background(colors.content)) {
			LeftToRight {
				LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
					items(lines) { line ->
						val time = remember(line) { DateFormat.format("HH:mm:ss", Date(line.time)) }
						Text(
							if (line.kind == ConsoleLine.Kind.COMMAND) "$time  ${line.text}" else line.text,
							Modifier.padding(vertical = 1.dp),
							style = GitTheme.code,
							color =
								when (line.kind) {
									ConsoleLine.Kind.COMMAND -> colors.link
									ConsoleLine.Kind.OUTPUT -> colors.foreground
									ConsoleLine.Kind.ERROR -> colors.error
								},
						)
					}
				}
			}
		}
	}
}
