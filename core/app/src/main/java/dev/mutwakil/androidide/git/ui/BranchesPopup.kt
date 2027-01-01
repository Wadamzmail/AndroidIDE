package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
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
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.UiText
import dev.mutwakil.androidide.git.core.models.GitBranch
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitRefKind
import dev.mutwakil.androidide.git.core.models.GitTag
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.PullRequest
import org.eclipse.jgit.lib.Constants

/** The branches and tags with what can be done with them, as behind the branch name in Android Studio. */
@Composable
fun BranchesPopup(
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var search by rememberSaveable { mutableStateOf("") }
	var collapsed by rememberSaveable { mutableStateOf(setOf("tags")) }
	val isIdle = state.status.state == GitOperationState.NONE

	fun matches(name: String) = name.contains(search.trim(), ignoreCase = true)
	val branches = state.branches.filter { matches(it.name) }
	val local = branches.filter { !it.isRemote }.sortedByDescending { it.isCurrent }
	val recent = state.recentBranches.mapNotNull { name -> local.firstOrNull { it.name == name } }
	val sections =
		listOf(
			Triple("recent", stringResource(R.string.git_recent), recent),
			Triple("local", stringResource(R.string.git_local_branches), local),
			Triple("remote", stringResource(R.string.git_remote_branches), branches.filter { it.isRemote }),
		)
	val tags = state.tags.filter { matches(it.name) }
	val tagsTitle = stringResource(R.string.git_tags)

	fun leave(action: () -> Unit) {
		onDismiss()
		action()
	}

	GitDialogFrame(
		title = stringResource(R.string.git_branches),
		onDismiss = onDismiss,
		confirm = null,
		onConfirm = {},
		dismiss = stringResource(R.string.git_close),
	) {
		TextInput(search, { search = it }, Modifier.fillMaxWidth(), stringResource(R.string.git_search_branches), icon = GitIcons.Search)
		LazyColumn(Modifier.heightIn(max = 420.dp).fillMaxWidth()) {
			if (search.isBlank()) {
				item {
					Column {
						PopupAction(GitIcons.Update, stringResource(R.string.git_update_project), isIdle) { leave(viewModel::update) }
						PopupAction(GitIcons.Push, stringResource(R.string.git_push_dots), state.branch != null) {
							leave { state.branch?.let { viewModel.open(GitDialog.Push(it.name)) } }
						}
						PopupAction(GitIcons.Add, stringResource(R.string.git_new_branch_dots), isIdle) {
							leave { viewModel.open(GitDialog.NewBranch(null, state.headLabel)) }
						}
						PopupAction(GitIcons.History, stringResource(R.string.git_checkout_revision_dots), isIdle) {
							leave { viewModel.open(GitDialog.CheckoutRevision) }
						}
						HorizontalLine(Modifier.padding(vertical = 4.dp))
					}
				}
			}
			for ((id, title, content) in sections) {
				if (content.isEmpty()) continue
				val isOpen = search.isNotBlank() || id !in collapsed
				item(key = id) { SectionHeader(title, isOpen) { collapsed = if (id in collapsed) collapsed - id else collapsed + id } }
				if (isOpen) {
					items(content, key = { "$id:${it.fullName}" }) { BranchRow(viewModel, state, it, isIdle, ::leave) }
				}
			}
			if (tags.isNotEmpty()) {
				val isOpen = search.isNotBlank() || "tags" !in collapsed
				item(key = "tags") {
					SectionHeader(tagsTitle, isOpen) { collapsed = if ("tags" in collapsed) collapsed - "tags" else collapsed + "tags" }
				}
				if (isOpen) items(tags, key = { "tag:${it.name}" }) { TagRow(viewModel, it, isIdle, ::leave) }
			}
			if (branches.isEmpty() && tags.isEmpty()) {
				item { Label(stringResource(R.string.git_no_branches_found), Modifier.padding(16.dp), GitTheme.small) }
			}
		}
	}
}

@Composable
private fun PopupAction(
	icon: GitIcon,
	text: String,
	enabled: Boolean,
	onClick: () -> Unit,
) {
	SelectableRow(Modifier.heightIn(min = 40.dp), onClick = { if (enabled) onClick() }) {
		Spacer(Modifier.width(8.dp))
		Icon(icon)
		Spacer(Modifier.width(8.dp))
		Label(text, color = if (enabled) GitTheme.colors.foreground else GitTheme.colors.disabled)
	}
}

@Composable
private fun SectionHeader(
	title: String,
	isOpen: Boolean,
	onClick: () -> Unit,
) {
	SelectableRow(Modifier.heightIn(min = 36.dp), onClick = onClick) {
		Icon(if (isOpen) GitIcons.ChevronDown else GitIcons.ChevronRight)
		Label(title, Modifier.padding(start = 4.dp), GitTheme.small)
	}
}

@Composable
private fun BranchRow(
	viewModel: GitViewModel,
	state: GitUiState,
	branch: GitBranch,
	isIdle: Boolean,
	leave: (() -> Unit) -> Unit,
) {
	var menu by remember { mutableStateOf(false) }
	val resources = LocalResources.current
	Box {
		SelectableRow(Modifier.heightIn(min = 40.dp), onClick = { menu = true }) {
			Spacer(Modifier.width(20.dp))
			RefIcon(
				when {
					branch.isCurrent -> GitRefKind.HEAD
					branch.isRemote -> GitRefKind.REMOTE_BRANCH
					else -> GitRefKind.LOCAL_BRANCH
				},
			)
			Label(branch.name, Modifier.weight(1f).padding(horizontal = 8.dp))
			Tracking(branch)
			branch.upstream?.let { Label(it, Modifier.widthIn(max = 130.dp).padding(horizontal = 6.dp), GitTheme.small) }
			Icon(GitIcons.ChevronRight)
		}
		Menu(menu, { menu = false }) { menuOf(viewModel, state, branch, isIdle, leave, resources::getString) }
	}
}

/** How many commits a branch and the one that it tracks do not have in common. */
@Composable
fun Tracking(branch: GitBranch) {
	if (branch.behind > 0) {
		Icon(GitIcons.Update)
		Label("${branch.behind}", style = GitTheme.small)
	}
	if (branch.ahead > 0) {
		Icon(GitIcons.Push)
		Label("${branch.ahead}", style = GitTheme.small)
	}
}

private fun menuOf(
	viewModel: GitViewModel,
	state: GitUiState,
	branch: GitBranch,
	isIdle: Boolean,
	leave: (() -> Unit) -> Unit,
	string: (Int) -> String,
): List<MenuItem> {
	val name = branch.name
	val current = state.branch?.name

	fun action(
		text: Int,
		icon: GitIcon? = null,
		enabled: Boolean = isIdle,
		run: () -> Unit,
	) = MenuItem.Action(string(text), icon, enabled) { leave(run) }

	return buildList {
		add(MenuItem.Header(name))
		if (!branch.isCurrent) add(action(R.string.git_checkout) { viewModel.checkout(branch.revision) })
		add(action(R.string.git_new_branch_from_dots, GitIcons.Add) { viewModel.open(GitDialog.NewBranch(branch.revision, name)) })
		if (!branch.isCurrent && current != null) {
			if (!branch.isRemote) add(action(R.string.git_checkout_and_rebase) { viewModel.checkoutAndRebase(branch.revision, state.branch.revision) })
			add(MenuItem.Separator)
			add(
				action(R.string.git_compare_with_current, GitIcons.Diff, enabled = true) {
					viewModel.open(GitDialog.Compare(UiText(R.string.git_compare_title, current, name), GitVersion.Commit(state.branch.revision), GitVersion.Commit(branch.revision)))
				},
			)
		}
		add(
			action(R.string.git_diff_with_working_tree, enabled = true) {
				viewModel.open(
					GitDialog.Compare(UiText(R.string.git_compare_title, name, string(R.string.git_local)), GitVersion.Commit(branch.revision), GitVersion.WorkTree),
				)
			},
		)
		if (!branch.isCurrent) {
			add(MenuItem.Separator)
			add(action(R.string.git_rebase_current_onto) { viewModel.rebase(branch.revision) })
			add(action(R.string.git_merge_into_current, GitIcons.Merge) { viewModel.merge(branch.revision) })
			branch.remoteName?.let { remote ->
				add(action(R.string.git_pull_with_merge) { viewModel.pull(PullRequest(remote, branch.localName)) })
				add(action(R.string.git_pull_with_rebase) { viewModel.pull(PullRequest(remote, branch.localName, rebase = true)) })
			}
		}
		add(MenuItem.Separator)
		if (branch.isCurrent) add(action(R.string.git_update, GitIcons.Update) { viewModel.update() })
		if (!branch.isRemote) {
			add(action(R.string.git_push_dots, GitIcons.Push, enabled = true) { viewModel.open(GitDialog.Push(name)) })
			if (branch.upstream != null) add(action(R.string.git_stop_tracking, enabled = true) { viewModel.setUpstream(name, null) })
			add(MenuItem.Separator)
			add(action(R.string.git_rename_dots, GitIcons.Edit) { viewModel.open(GitDialog.RenameBranch(name)) })
		} else if (current != null) {
			add(action(R.string.git_track_with_current, enabled = true) { viewModel.setUpstream(current, name) })
		}
		if (!branch.isCurrent) add(action(R.string.git_delete_dots, GitIcons.Delete, enabled = true) { viewModel.deleteBranch(branch) })
	}
}

@Composable
private fun TagRow(
	viewModel: GitViewModel,
	tag: GitTag,
	isIdle: Boolean,
	leave: (() -> Unit) -> Unit,
) {
	var menu by remember { mutableStateOf(false) }
	val resources = LocalResources.current
	Box {
		SelectableRow(Modifier.heightIn(min = 40.dp), onClick = { menu = true }) {
			Spacer(Modifier.width(20.dp))
			RefIcon(GitRefKind.TAG)
			Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
				Label(tag.name, Modifier.padding(horizontal = 8.dp))
				tag.message?.let { Label(it.lineSequence().first(), style = GitTheme.small) }
			}
			Icon(GitIcons.ChevronRight)
		}
		Menu(menu, { menu = false }) {
			listOf(
				MenuItem.Header(tag.name),
				MenuItem.Action(resources.getString(R.string.git_checkout), enabled = isIdle) { leave { viewModel.checkout(Constants.R_TAGS + tag.name) } },
				MenuItem.Action(resources.getString(R.string.git_merge_into_current), GitIcons.Merge, isIdle) { leave { viewModel.merge(Constants.R_TAGS + tag.name) } },
				MenuItem.Action(resources.getString(R.string.git_push_tag), GitIcons.Push) { leave { viewModel.pushTag(tag.name) } },
				MenuItem.Action(resources.getString(R.string.git_delete_dots), GitIcons.Delete) { leave { viewModel.deleteTag(tag.name) } },
			)
		}
	}
}
