package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.ChangeGroup
import dev.mutwakil.androidide.git.ChangeRow
import dev.mutwakil.androidide.git.ChangeTree
import dev.mutwakil.androidide.git.CommitDraft
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitVersion

private const val CONFLICTS = "conflicts"
private const val CHANGES = "changes"
private const val UNVERSIONED = "unversioned"

@Composable
fun CommitTab(
	viewModel: GitViewModel,
	state: GitUiState,
	host: GitHost,
	modifier: Modifier = Modifier,
) {
	val draft by viewModel.draft.collectAsStateWithLifecycle()
	var byDirectory by rememberSaveable { mutableStateOf(true) }
	var collapsed by rememberSaveable { mutableStateOf(emptySet<String>()) }
	var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }

	val status = state.status
	val groups =
		listOf(
			ChangeGroup(CONFLICTS, stringResource(R.string.git_merge_conflicts), status.conflicted),
			ChangeGroup(CHANGES, stringResource(R.string.git_changes), status.changes),
			ChangeGroup(UNVERSIONED, stringResource(R.string.git_unversioned_files), status.untracked),
		)
	val rows = remember(status, byDirectory, collapsed, groups) { ChangeTree.rows(groups, byDirectory, collapsed) }
	val selected = rows.firstOrNull { it.key == selectedKey }
	val actions = ChangeActions(viewModel, host, state)

	fun toggle(row: ChangeRow) {
		collapsed = if (row.isCollapsed) collapsed - row.key else collapsed + row.key
	}

	Column(modifier) {
		Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
			ToolButton(GitIcons.Refresh, stringResource(R.string.git_refresh)) { viewModel.refresh() }
			ToolButton(
				GitIcons.Revert,
				stringResource(R.string.git_rollback),
				enabled = actions.rollbackTargets(selected, draft).isNotEmpty(),
			) { viewModel.rollback(actions.rollbackTargets(selected, draft)) }
			ToolButton(GitIcons.Diff, stringResource(R.string.git_show_diff), enabled = selected != null) {
				selected?.let { actions.showDiff(it.changes) }
			}
			ToolButton(GitIcons.Shelve, stringResource(R.string.git_stash_changes), enabled = status.changes.isNotEmpty()) {
				viewModel.open(GitDialog.Stash)
			}
			VerticalLine()
			ToolButton(GitIcons.Groups, stringResource(R.string.git_group_by_directory), selected = byDirectory) { byDirectory = !byDirectory }
			ToolButton(GitIcons.ExpandAll, stringResource(R.string.git_expand_all)) { collapsed = emptySet() }
			ToolButton(GitIcons.CollapseAll, stringResource(R.string.git_collapse_all)) {
				collapsed = ChangeTree.keysToCollapse(groups, byDirectory)
			}
			Spacer(Modifier.weight(1f))
			CommitOptions(viewModel, draft, host)
		}
		HorizontalLine()

		Box(Modifier.weight(1f).fillMaxWidth().background(GitTheme.colors.background)) {
			if (rows.isEmpty()) {
				CenteredText(stringResource(R.string.no_uncommitted_changes), Modifier.fillMaxSize())
			} else {
				LazyColumn(Modifier.fillMaxSize()) {
					items(rows, key = { it.key }) { row ->
						ChangeTreeRow(
							row = row,
							draft = draft,
							required = state.required,
							selected = row.key == selectedKey,
							showDirectory = !byDirectory,
							actions = actions,
							onToggle = { toggle(row) },
							onSelect = { selectedKey = row.key },
							onCheck = viewModel::setChecked,
						)
					}
				}
			}
		}
		HorizontalLine()
		CommitMessage(viewModel, state, draft, host)
	}
}

@Composable
private fun ChangeTreeRow(
	row: ChangeRow,
	draft: CommitDraft,
	required: Set<String>,
	selected: Boolean,
	showDirectory: Boolean,
	actions: ChangeActions,
	onToggle: () -> Unit,
	onSelect: () -> Unit,
	onCheck: (List<String>, Boolean) -> Unit,
) {
	var menu by remember { mutableStateOf(false) }
	val isConflict = row.changes.first().type == ChangeType.CONFLICTED
	val resources = LocalResources.current
	Box {
		SelectableRow(
			RowModifier,
			selected = selected,
			onLongClick = {
				onSelect()
				menu = true
			},
			onClick = {
				onSelect()
				// A second tap opens the diff, as a double click does in Android Studio
				if (selected && row.kind == ChangeRow.Kind.FILE) {
					if (isConflict) actions.mergeConflict(row.change) else actions.showDiff(row.changes)
				} else if (row.kind != ChangeRow.Kind.FILE && selected) {
					onToggle()
				}
			},
		) {
			Expander(row, onToggle)
			if (!isConflict) {
				val paths = row.changes.map { it.path }
				val checked = paths.count { it in draft.checked || it in required }
				// The others are committed in any case
				val free = paths - required
				TreeCheckBox(
					when (checked) {
						0 -> ToggleableState.Off
						paths.size -> ToggleableState.On
						else -> ToggleableState.Indeterminate
					},
					row.label,
					enabled = free.isNotEmpty(),
				) { onCheck(free, checked != paths.size) }
			}
			ChangeRowContent(row, showDirectory, onToggle)
			if (isConflict && row.kind == ChangeRow.Kind.GROUP) {
				Spacer(Modifier.weight(1f))
				Link(stringResource(R.string.git_resolve)) { actions.resolveConflicts() }
			}
		}
		Menu(menu, { menu = false }) { actions.menuOf(row.changes, resources::getString) }
	}
}

/** What can be done with changed files. */
private class ChangeActions(
	private val viewModel: GitViewModel,
	private val host: GitHost,
	private val state: GitUiState,
) {
	private val head: GitVersion
		get() = if (state.head == null) GitVersion.Empty else GitVersion.Commit("HEAD")

	/** The files of the selected row, or the checked ones if there is none. */
	fun rollbackTargets(
		selected: ChangeRow?,
		draft: CommitDraft,
	): List<FileChange> {
		val changes = selected?.changes ?: state.status.changes.filter { it.path in draft.checked }
		return changes.filter { it.type != ChangeType.UNTRACKED && it.type != ChangeType.CONFLICTED }
	}

	fun showDiff(changes: List<FileChange>) {
		// The arrows of the diff go through all changed files, also from a single one
		val all = if (changes.size > 1) changes else state.status.run { this.changes + untracked + conflicted }
		val index = all.indexOfFirst { it.path == changes.first().path }.coerceAtLeast(0)
		viewModel.open(GitDialog.Diff(DiffRequest(all[index].path, all, index, head, GitVersion.WorkTree)))
	}

	fun resolveConflicts() = viewModel.open(GitDialog.Conflicts)

	fun mergeConflict(change: FileChange) = viewModel.open(GitDialog.MergeEditor(change.path))

	fun menuOf(
		changes: List<FileChange>,
		string: (Int) -> String,
	): List<MenuItem> {
		val paths = changes.map { it.path }
		val single = changes.singleOrNull()
		val file = single?.let { viewModel.fileOf(it.path) }
		if (changes.first().type == ChangeType.CONFLICTED) {
			return listOfNotNull(
				single?.let { MenuItem.Action(string(R.string.git_merge_dialog), GitIcons.Merge) { mergeConflict(it) } },
				MenuItem.Action(string(R.string.git_resolve)) { resolveConflicts() },
				file?.let { MenuItem.Action(string(R.string.git_jump_to_source), GitIcons.Edit) { host.openFile(it) } },
				MenuItem.Action(string(R.string.mark_as_resolved)) { viewModel.markResolved(paths) },
			)
		}
		val untracked = changes.filter { it.type == ChangeType.UNTRACKED }
		val tracked = changes - untracked.toSet()
		return buildList {
			add(MenuItem.Action(string(R.string.git_show_diff), GitIcons.Diff) { showDiff(changes) })
			if (file != null) {
				add(MenuItem.Action(string(R.string.git_jump_to_source), GitIcons.Edit, single.type != ChangeType.DELETED) { host.openFile(file) })
			}
			add(MenuItem.Separator)
			if (tracked.isNotEmpty()) {
				add(MenuItem.Action(string(R.string.git_rollback_dots), GitIcons.Revert) { viewModel.rollback(tracked) })
			}
			if (untracked.isNotEmpty()) {
				add(MenuItem.Action(string(R.string.git_add_to_git), GitIcons.Add) { viewModel.addToGit(untracked.map { it.path }) })
				add(MenuItem.Action(string(R.string.git_add_to_gitignore)) { viewModel.ignore(untracked.map { it.path }) })
			}
			add(
				MenuItem.Action(string(R.string.git_create_patch), GitIcons.Patch) {
					viewModel.createPatch("local-changes", head, GitVersion.WorkTree, changes.flatMap { listOfNotNull(it.path, it.oldPath) })
				},
			)
			add(MenuItem.Action(string(R.string.git_delete_dots), GitIcons.Delete) { viewModel.deleteFiles(changes) })
			if (single != null) {
				add(MenuItem.Separator)
				if (single.type != ChangeType.UNTRACKED) {
					add(MenuItem.Action(string(R.string.git_show_history), GitIcons.History) { viewModel.open(GitDialog.FileHistory(single.path)) })
				}
				if (single.type == ChangeType.MODIFIED) {
					add(MenuItem.Action(string(R.string.git_annotate), GitIcons.User) { viewModel.open(GitDialog.Blame(single.path)) })
				}
				add(MenuItem.Action(string(R.string.git_copy_path), GitIcons.Copy) { host.copy(single.path) })
			}
		}
	}
}

@Composable
private fun CommitOptions(
	viewModel: GitViewModel,
	draft: CommitDraft,
	host: GitHost,
) {
	val watermark by viewModel.watermark.collectAsStateWithLifecycle()
	val resources = LocalResources.current
	MenuButton(GitIcons.Settings, stringResource(R.string.git_commit_options)) {
		listOfNotNull(
			MenuItem.Action(resources.getString(R.string.git_sign_off), checked = draft.signOff) { viewModel.setSignOff(!draft.signOff) },
			host.watermark?.let {
				MenuItem.Action(resources.getString(R.string.add_commit_watermark), checked = watermark) { viewModel.setWatermark(!watermark) }
			},
			MenuItem.Separator,
			MenuItem.Action(resources.getString(R.string.git_author_dots), GitIcons.User) { host.openGitPreferences() },
		)
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommitMessage(
	viewModel: GitViewModel,
	state: GitUiState,
	draft: CommitDraft,
	host: GitHost,
) {
	val status = state.status
	val isMerge = status.state != GitOperationState.NONE
	val canCommit =
		draft.message.isNotBlank() && status.conflicted.isEmpty() &&
			status.state != GitOperationState.REBASING && (draft.checked.isNotEmpty() || draft.amend || isMerge)
	Column(Modifier.padding(horizontal = 8.dp)) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			CheckBox(stringResource(R.string.git_amend), draft.amend, enabled = state.head != null && !isMerge, onChange = viewModel::setAmend)
			Spacer(Modifier.weight(1f))
			MessageHistory(viewModel)
		}
		TextInput(
			value = draft.message,
			onChange = viewModel::setMessage,
			modifier = Modifier.fillMaxWidth().heightIn(max = 110.dp),
			placeholder = stringResource(R.string.git_commit_message),
			singleLine = false,
		)
		FlowRow(
			Modifier.padding(vertical = 8.dp),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			GitButton(stringResource(if (draft.amend) R.string.git_amend_commit else R.string.commit), primary = true, enabled = canCommit) {
				viewModel.commit(push = false, host.watermark)
			}
			// Without a branch there is nothing to push
			GitButton(stringResource(R.string.git_commit_and_push), enabled = canCommit && state.branch != null) { viewModel.commit(push = true, host.watermark) }
		}
	}
}

@Composable
private fun MessageHistory(viewModel: GitViewModel) {
	var requested by remember { mutableStateOf(0) }
	val messages by produceState(emptyList<String>(), requested) {
		value = viewModel.query { history.recentMessages() }.getOrDefault(emptyList())
	}
	var expanded by remember { mutableStateOf(false) }
	Box {
		ToolButton(GitIcons.History, stringResource(R.string.git_commit_message_history)) {
			requested++
			expanded = true
		}
		Menu(expanded && messages.isNotEmpty(), { expanded = false }) {
			messages.map { message -> MenuItem.Action(message.lineSequence().first()) { viewModel.setMessage(message) } }
		}
	}
}
