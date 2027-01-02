package dev.mutwakil.androidide.git.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitTask
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitUiState.Availability
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitVersion

private enum class GitTab(
	@param:StringRes val title: Int,
) {
	COMMIT(R.string.commit),
	LOG(R.string.git_log),
	STASH(R.string.git_stash),
	CONSOLE(R.string.git_console),
}

/** The git tool window of Android Studio, laid out for a phone. */
@Composable
fun GitToolWindow(
	viewModel: GitViewModel,
	host: GitHost,
	modifier: Modifier = Modifier,
) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val task by viewModel.task.collectAsStateWithLifecycle()
	val dialogs by viewModel.dialogs.collectAsStateWithLifecycle()
	var tab by rememberSaveable { mutableStateOf(GitTab.COMMIT) }

	Column(modifier.fillMaxSize().background(GitTheme.colors.background)) {
		when (state.availability) {
			Availability.LOADING -> {
				ProgressBar(null, Modifier.fillMaxWidth())
			}

			Availability.NO_REPOSITORY -> {
				TaskBar(task, viewModel::cancelTask)
				CenteredText(stringResource(R.string.not_a_git_repo), Modifier.fillMaxSize()) {
					GitButton(stringResource(R.string.initialize_git_repository), primary = true, enabled = task == null) { viewModel.initRepository() }
				}
			}

			Availability.FAILED -> {
				TaskBar(task, viewModel::cancelTask)
				CenteredText(state.error.orEmpty(), Modifier.fillMaxSize()) {
					GitButton(stringResource(R.string.retry), primary = true) { viewModel.refresh() }
				}
			}

			Availability.READY -> {
				BoxWithConstraints(Modifier.fillMaxWidth()) {
					val isWide = maxWidth >= 640.dp
					Column {
						Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
							BranchWidget(viewModel, state, Modifier.weight(1f, fill = !isWide))
							if (isWide) {
								VerticalLine()
								Tabs(tab, Modifier.weight(1f)) { tab = it }
							}
							MainActions(viewModel, state, host)
						}
						if (!isWide) Tabs(tab, Modifier.fillMaxWidth()) { tab = it }
						HorizontalLine()
					}
				}
				TaskBar(task, viewModel::cancelTask)
				state.error?.let { ErrorBar(it) }
				OperationBanner(viewModel, state, isIdle = task == null)
				val content = Modifier.weight(1f).fillMaxWidth()
				when (tab) {
					GitTab.COMMIT -> CommitTab(viewModel, state, host, content)
					GitTab.LOG -> LogTab(viewModel, state, host, content)
					GitTab.STASH -> StashTab(viewModel, state, content)
					GitTab.CONSOLE -> ConsoleTab(viewModel, host, content)
				}
			}
		}
	}
	for (dialog in dialogs) GitDialogContent(dialog, viewModel, state, host)
}

@Composable
private fun Tabs(
	selected: GitTab,
	modifier: Modifier,
	onSelect: (GitTab) -> Unit,
) {
	Row(modifier.horizontalScroll(rememberScrollState())) {
		for (tab in GitTab.entries) Tab(stringResource(tab.title), tab == selected) { onSelect(tab) }
	}
}

/** The current branch, which opens the list of all. */
@Composable
private fun BranchWidget(
	viewModel: GitViewModel,
	state: GitUiState,
	modifier: Modifier,
) {
	var isOpen by rememberSaveable { mutableStateOf(false) }
	Row(modifier) {
		Row(
			Modifier
				.clip(RoundedCornerShape(8.dp))
				.clickable(onClickLabel = stringResource(R.string.git_branches), role = Role.Button) { isOpen = true }
				.heightIn(min = 40.dp)
				.padding(horizontal = 8.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Icon(GitIcons.Branch)
			Label(state.headLabel, Modifier.weight(1f, fill = false).padding(horizontal = 6.dp), GitTheme.title)
			state.branch?.let { Tracking(it) }
			Icon(GitIcons.ChevronDown)
		}
	}
	if (isOpen) BranchesPopup(viewModel, state) { isOpen = false }
}

@Composable
private fun RowScope.MainActions(
	viewModel: GitViewModel,
	state: GitUiState,
	host: GitHost,
) {
	val isIdle = state.status.state == GitOperationState.NONE
	val branch = state.branch
	val resources = LocalResources.current
	val context = LocalContext.current
	ToolButton(GitIcons.Update, stringResource(R.string.git_update_project), enabled = isIdle && branch != null) { viewModel.update() }
	ToolButton(
		GitIcons.Push,
		stringResource(R.string.git_push),
		enabled = branch != null && state.head != null,
	) { branch?.let { viewModel.open(GitDialog.Push(it.name)) } }
	ToolButton(GitIcons.Fetch, stringResource(R.string.git_fetch)) { viewModel.fetch() }
	MenuButton(GitIcons.MoreVertical, stringResource(R.string.git_more)) {
		val current = host.currentFile?.let(viewModel::pathOf)
		buildList {
			fun action(
				text: Int,
				icon: GitIcon? = null,
				enabled: Boolean = true,
				onClick: () -> Unit,
			) = add(MenuItem.Action(resources.getString(text), icon, enabled, onClick = onClick))

			if (current != null) {
				add(MenuItem.Header(current.substringAfterLast('/')))
				action(R.string.git_show_diff, GitIcons.Diff) { viewModel.open(GitDialog.Diff(diffOf(current, state))) }
				action(R.string.git_show_history, GitIcons.History) { viewModel.open(GitDialog.FileHistory(current)) }
				action(R.string.git_annotate, GitIcons.User) { viewModel.open(GitDialog.Blame(current)) }
				add(MenuItem.Separator)
			}
			action(R.string.git_pull_dots, GitIcons.Update, isIdle && branch != null) { viewModel.open(GitDialog.Pull) }
			action(R.string.git_merge_dots, GitIcons.Merge, isIdle && state.head != null) { viewModel.open(GitDialog.Merge(null)) }
			action(R.string.git_rebase_dots, enabled = isIdle && branch != null) { viewModel.open(GitDialog.Rebase(null)) }
			add(MenuItem.Separator)
			action(R.string.git_new_branch_dots, GitIcons.Branch, isIdle) { viewModel.open(state.newBranch) }
			action(R.string.git_new_tag_dots, enabled = state.head != null) { state.newTag?.let(viewModel::open) }
			action(R.string.git_checkout_revision_dots, enabled = isIdle) { viewModel.open(GitDialog.CheckoutRevision) }
			add(MenuItem.Separator)
			action(R.string.git_create_patch_from_changes, GitIcons.Patch, state.head != null && !state.status.isClean) {
				viewModel.createPatch(context.getString(R.string.git_local_changes_file), GitVersion.Commit("HEAD"), GitVersion.WorkTree)
			}
			action(R.string.git_apply_patch_dots) { viewModel.open(GitDialog.ApplyPatch()) }
			add(MenuItem.Separator)
			action(R.string.git_manage_remotes) { viewModel.open(GitDialog.Remotes) }
			action(R.string.git_credentials_clear) { host.clearCredentials() }
			action(R.string.git_settings, GitIcons.Settings) { host.openGitPreferences() }
		}
	}
}

private fun diffOf(
	path: String,
	state: GitUiState,
): DiffRequest {
	val change = state.status.run { changes + untracked + conflicted }.firstOrNull { it.path == path } ?: FileChange(path, ChangeType.MODIFIED)
	val head = state.head?.let(GitVersion::Commit) ?: GitVersion.Empty
	return DiffRequest(path, listOf(change), 0, head, GitVersion.WorkTree)
}

/** What is running in the background, with a button to stop it if that is safe. */
@Composable
private fun TaskBar(
	task: GitTask?,
	onCancel: () -> Unit,
) {
	if (task == null) return
	val context = LocalContext.current
	Column {
		ProgressBar(task.progress?.fraction, Modifier.fillMaxWidth())
		Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
			val detail = task.progress?.task?.takeIf { it.isNotBlank() }
			Label(task.title.get(context) + if (detail == null) "…" else ": $detail", Modifier.weight(1f), GitTheme.small)
			if (task.isCancellable) ToolButton(GitIcons.Stop, stringResource(R.string.cancel), onClick = onCancel)
		}
	}
}

/** Tells that the state of the repository could not be read, so what is shown may be old. */
@Composable
private fun ErrorBar(error: String) {
	Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
		Icon(GitIcons.StatusError)
		Label(error, Modifier.padding(start = 8.dp), color = GitTheme.colors.error, maxLines = 3)
	}
}

/** Tells that git is in the middle of a merge or a rebase, and how to get out of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OperationBanner(
	viewModel: GitViewModel,
	state: GitUiState,
	isIdle: Boolean,
) {
	val operation = state.status.state
	if (operation == GitOperationState.NONE) return
	val hasConflicts = state.status.conflicted.isNotEmpty()
	val name =
		when (operation) {
			GitOperationState.MERGING -> R.string.git_merging
			GitOperationState.REBASING -> R.string.git_rebasing
			GitOperationState.CHERRY_PICKING -> R.string.git_cherry_picking
			GitOperationState.REVERTING -> R.string.git_reverting
			GitOperationState.NONE -> return
		}
	Column(Modifier.fillMaxWidth().background(GitTheme.colors.warningBackground).padding(horizontal = 12.dp, vertical = 4.dp)) {
		Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
			Icon(GitIcons.StatusWarning)
			Spacer(Modifier.width(8.dp))
			Label(
				stringResource(name) + if (hasConflicts) " " + stringResource(R.string.git_has_conflicts) else "",
				maxLines = 3,
			)
		}
		FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			if (hasConflicts) {
				Link(stringResource(R.string.git_resolve)) { viewModel.open(GitDialog.Conflicts) }
			} else {
				Link(stringResource(R.string.git_continue), enabled = isIdle) { viewModel.continueOperation() }
			}
			if (operation == GitOperationState.REBASING) {
				// Not known if the rebase moved on while the status was read, which is then read again
				val stop = state.status.stop
				Link(stringResource(R.string.git_skip), enabled = isIdle && stop != null) { if (stop != null) viewModel.skipCommit(stop) }
			}
			Link(stringResource(R.string.git_abort), enabled = isIdle) { viewModel.abortOperation() }
		}
	}
}
