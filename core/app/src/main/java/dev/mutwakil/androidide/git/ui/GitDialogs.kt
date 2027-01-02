package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.PushPreview
import dev.mutwakil.androidide.git.core.GitCredentials
import dev.mutwakil.androidide.git.core.PatchLines
import dev.mutwakil.androidide.git.core.models.GitRemote
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.MergeOptions.FastForward
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.ResetMode
import dev.mutwakil.androidide.preferences.internal.GitPreferences
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository

@Composable
fun GitDialogContent(
	dialog: GitDialog,
	viewModel: GitViewModel,
	state: GitUiState,
	host: GitHost,
) {
	val close = { viewModel.close(dialog) }
	val context = LocalContext.current
	when (dialog) {
		is GitDialog.NewBranch -> NewBranchDialog(dialog, viewModel, state, close)

		is GitDialog.NewTag -> NewTagDialog(dialog, viewModel, state, close)

		is GitDialog.RenameBranch -> RenameDialog(dialog, viewModel, state, close)

		GitDialog.CheckoutRevision -> {
			ChooserDialog(
				title = stringResource(R.string.git_checkout_revision),
				values = { state.otherRefs },
				onDismiss = close,
				allowsOther = true,
				placeholder = stringResource(R.string.git_revision_hint),
			) { viewModel.checkout(it) }
		}

		is GitDialog.Merge -> MergeDialog(viewModel, state, close)

		is GitDialog.Rebase -> {
			ChooserDialog(
				title = stringResource(R.string.git_rebase_onto, state.headLabel),
				values = { state.otherRefs },
				onDismiss = close,
				allowsOther = true,
				placeholder = stringResource(R.string.git_revision_hint),
			) { viewModel.rebase(it) }
		}

		GitDialog.Pull -> PullDialog(viewModel, state, close)

		is GitDialog.Push -> PushDialog(dialog, viewModel, state, close)

		is GitDialog.Reset -> ResetDialog(dialog, viewModel, close)

		GitDialog.Remotes -> RemotesDialog(viewModel, state, close)

		is GitDialog.Credentials -> CredentialsDialog(dialog, close)

		is GitDialog.Identity -> IdentityDialog(dialog, close)

		GitDialog.Stash -> StashDialog(viewModel, state, close)

		is GitDialog.Confirm -> {
			GitDialogFrame(dialog.title.get(context), {
				close()
				dialog.decline?.invoke()
			}, dialog.confirm.get(context), {
				close()
				dialog.action()
			}) { Message(dialog.message.get(context)) }
		}

		is GitDialog.Failure -> {
			GitDialogFrame(dialog.title.get(context), close, stringResource(android.R.string.ok), close, dismiss = null) {
				Row {
					Icon(GitIcons.StatusError)
					Spacer(Modifier.width(8.dp))
					Message(dialog.message.get(context))
				}
			}
		}

		is GitDialog.LocalChanges -> LocalChangesDialog(dialog, viewModel, close)

		is GitDialog.RemoteHasMore -> RemoteHasMoreDialog(dialog, viewModel, state, close)

		GitDialog.Conflicts -> ConflictsDialog(viewModel, state, host, close)

		is GitDialog.MergeEditor -> MergeEditor(dialog, viewModel, state, close)

		is GitDialog.Diff -> DiffScreen(dialog, viewModel, host, close)

		is GitDialog.FileHistory -> FileHistoryScreen(dialog.path, viewModel, host, close)

		is GitDialog.Blame -> BlameScreen(dialog.path, viewModel, close)

		is GitDialog.RebaseEditor -> RebaseEditor(dialog, viewModel, close)

		is GitDialog.Reword -> {
			MessageDialog(stringResource(R.string.git_edit_commit_message), dialog.commit.message, close) {
				close()
				viewModel.reword(dialog, it)
			}
		}

		is GitDialog.Squash -> {
			MessageDialog(stringResource(R.string.git_squash), dialog.commits.joinToString("\n\n") { it.message }, close) {
				close()
				viewModel.squash(dialog, it)
			}
		}

		is GitDialog.Compare -> CompareScreen(dialog, viewModel, close)

		is GitDialog.ApplyPatch -> ApplyPatchDialog(dialog, viewModel, close)
	}
}

/** A text that can be long, as it can have the names of many files in it. */
@Composable
private fun Message(
	text: String,
	shown: Int = 30,
) {
	val lines = text.lines()
	SelectionContainer {
		Text(if (lines.size > shown) (lines.take(shown) + "…").joinToString("\n") else text, style = GitTheme.text)
	}
}

private fun isValidRef(
	prefix: String,
	name: String,
) = Repository.isValidRefName(prefix + name)

/** The name for a branch or a tag, with what is wrong with it. */
@Composable
private fun NameField(
	label: String,
	name: String,
	error: String?,
	onChange: (String) -> Unit,
) {
	Field(label) {
		// Git has no spaces in names, and Android Studio replaces them too
		TextInput(name, { onChange(it.replace(' ', '-')) }, Modifier.fillMaxWidth(), isError = error != null)
		if (error != null) Label(error, style = GitTheme.small, color = GitTheme.colors.error, maxLines = 3)
	}
}

@Composable
private fun branchNameError(
	name: String,
	state: GitUiState,
): String? =
	when {
		name.isEmpty() -> null
		!isValidRef(Constants.R_HEADS, name) -> stringResource(R.string.git_create_branch_invalid_name)
		state.branches.any { !it.isRemote && it.name == name } -> stringResource(R.string.git_branch_already_exists, name)
		else -> null
	}

@Composable
private fun NewBranchDialog(
	dialog: GitDialog.NewBranch,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var name by rememberSaveable { mutableStateOf("") }
	var checkout by rememberSaveable { mutableStateOf(true) }
	val error = branchNameError(name, state)
	GitDialogFrame(
		title = stringResource(R.string.git_new_branch_from, dialog.label),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_create),
		onConfirm = {
			onDismiss()
			viewModel.createBranch(name, dialog.startPoint, checkout)
		},
		canConfirm = name.isNotEmpty() && error == null,
	) {
		NameField(stringResource(R.string.git_branch_name_hint), name, error) { name = it }
		CheckBox(stringResource(R.string.git_checkout_branch), checkout) { checkout = it }
	}
}

@Composable
private fun NewTagDialog(
	dialog: GitDialog.NewTag,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var name by rememberSaveable { mutableStateOf("") }
	var message by rememberSaveable { mutableStateOf("") }
	val error =
		when {
			name.isEmpty() -> null
			!isValidRef(Constants.R_TAGS, name) -> stringResource(R.string.git_invalid_name)
			state.tags.any { it.name == name } -> stringResource(R.string.git_tag_exists, name)
			else -> null
		}
	GitDialogFrame(
		title = stringResource(R.string.git_new_tag_at, dialog.label),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_create),
		onConfirm = {
			onDismiss()
			viewModel.createTag(name, dialog.revision, message)
		},
		canConfirm = name.isNotEmpty() && error == null,
	) {
		NameField(stringResource(R.string.git_tag_name), name, error) { name = it }
		Field(stringResource(R.string.git_message_optional)) { TextInput(message, { message = it }, Modifier.fillMaxWidth(), singleLine = false) }
	}
}

@Composable
private fun RenameDialog(
	dialog: GitDialog.RenameBranch,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var name by rememberSaveable { mutableStateOf(dialog.name) }
	val error = if (name == dialog.name) null else branchNameError(name, state)
	GitDialogFrame(
		title = stringResource(R.string.git_rename_branch, dialog.name),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_rename),
		onConfirm = {
			onDismiss()
			viewModel.renameBranch(dialog.name, name)
		},
		canConfirm = name.isNotEmpty() && name != dialog.name && error == null,
	) { NameField(stringResource(R.string.git_branch_name_hint), name, error) { name = it } }
}

@Composable
private fun MergeDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	val sources = remember(state.branches, state.tags) { state.otherRefs }
	var source by rememberSaveable { mutableStateOf(sources.firstOrNull().orEmpty()) }
	var fastForward by rememberSaveable { mutableStateOf(FastForward.ALLOWED) }
	var squash by rememberSaveable { mutableStateOf(false) }
	var noCommit by rememberSaveable { mutableStateOf(false) }
	var message by rememberSaveable { mutableStateOf("") }
	GitDialogFrame(
		title = stringResource(R.string.git_merge_into, state.headLabel),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_merge),
		onConfirm = {
			onDismiss()
			viewModel.merge(source, MergeOptions(fastForward, squash, !noCommit, message.ifBlank { null }))
		},
		canConfirm = source.isNotEmpty(),
	) {
		if (sources.isEmpty()) {
			Label(stringResource(R.string.git_no_branches_found))
			return@GitDialogFrame
		}
		Field(stringResource(R.string.git_branch)) { ComboBox(source, sources, { it }, Modifier.fillMaxWidth()) { source = it } }
		CheckBox("--no-ff", fastForward == FastForward.NEVER, enabled = !squash) { fastForward = if (it) FastForward.NEVER else FastForward.ALLOWED }
		CheckBox("--ff-only", fastForward == FastForward.ONLY, enabled = !squash) { fastForward = if (it) FastForward.ONLY else FastForward.ALLOWED }
		CheckBox("--squash", squash) {
			squash = it
			if (it) fastForward = FastForward.ALLOWED
		}
		CheckBox("--no-commit", noCommit) { noCommit = it }
		Field(stringResource(R.string.git_message_optional)) { TextInput(message, { message = it }, Modifier.fillMaxWidth(), singleLine = false) }
	}
}

@Composable
private fun PullDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	val remotes = state.remotes.map { it.name }
	val tracked = state.branches.firstOrNull { it.isRemote && it.name == state.branch?.upstream }
	var remote by rememberSaveable { mutableStateOf(tracked?.remoteName ?: remotes.firstOrNull { it == "origin" } ?: remotes.firstOrNull().orEmpty()) }
	val branches = state.branches.filter { it.isRemote && it.remoteName == remote }.map { it.localName }
	var branch by rememberSaveable(remote) {
		mutableStateOf(tracked?.takeIf { it.remoteName == remote }?.localName ?: branches.firstOrNull { it == state.branch?.name } ?: branches.firstOrNull().orEmpty())
	}
	var rebase by rememberSaveable { mutableStateOf(false) }
	var fastForward by rememberSaveable { mutableStateOf(FastForward.ALLOWED) }
	GitDialogFrame(
		title = stringResource(R.string.git_pull_to, state.headLabel),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_pull),
		onConfirm = {
			onDismiss()
			viewModel.pull(PullRequest(remote, branch, rebase, if (rebase) FastForward.ALLOWED else fastForward))
		},
		canConfirm = remote.isNotEmpty() && branch.isNotBlank(),
	) {
		if (remotes.isEmpty()) {
			Label(stringResource(R.string.git_error_no_remote), maxLines = 3)
			Link(stringResource(R.string.git_manage_remotes)) {
				onDismiss()
				viewModel.open(GitDialog.Remotes)
			}
			return@GitDialogFrame
		}
		Field(stringResource(R.string.git_remote)) { ComboBox(remote, remotes, { it }) { remote = it } }
		Field(stringResource(R.string.git_branch)) {
			// The branches are only known once they were fetched
			if (branches.isEmpty()) {
				TextInput(branch, { branch = it }, Modifier.fillMaxWidth(), "main")
			} else {
				ComboBox(branch, branches, { it }, Modifier.fillMaxWidth()) { branch = it }
			}
		}
		CheckBox("--rebase", rebase) { rebase = it }
		CheckBox("--ff-only", fastForward == FastForward.ONLY, enabled = !rebase) { fastForward = if (it) FastForward.ONLY else FastForward.ALLOWED }
		CheckBox("--no-ff", fastForward == FastForward.NEVER, enabled = !rebase) { fastForward = if (it) FastForward.NEVER else FastForward.ALLOWED }
	}
}

@Composable
private fun PushDialog(
	dialog: GitDialog.Push,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	val branch = state.branches.firstOrNull { !it.isRemote && it.name == dialog.branch }
	val tracked = state.branches.firstOrNull { it.isRemote && it.name == branch?.upstream }
	val remotes = state.remotes.map { it.name }
	var remote by rememberSaveable { mutableStateOf(dialog.remote ?: tracked?.remoteName ?: remotes.firstOrNull { it == "origin" } ?: remotes.firstOrNull().orEmpty()) }
	var target by rememberSaveable { mutableStateOf(dialog.remoteBranch ?: tracked?.localName ?: dialog.branch) }
	var force by rememberSaveable { mutableStateOf(false) }
	var tags by rememberSaveable { mutableStateOf(false) }
	// The first one can be added from here
	LaunchedEffect(remotes) { if (remote !in remotes) remotes.firstOrNull()?.let { remote = it } }
	val isNew = state.branches.none { it.isRemote && it.remoteName == remote && it.localName == target }
	val shown = listOf(remote, target.trim(), isNew, state.head)
	var preview by remember(shown) { mutableStateOf<PushPreview?>(null) }

	GitDialogFrame(
		title = stringResource(R.string.git_push_commits),
		onDismiss = onDismiss,
		confirm = stringResource(if (force) R.string.git_force_push else R.string.git_push),
		onConfirm = {
			onDismiss()
			preview?.let { viewModel.push(it.request(dialog.branch, force, tags)) }
		},
		// Only what was shown is pushed
		canConfirm = remote in remotes && preview?.let { it.remote == remote && it.remoteBranch == target.trim() } == true && isValidRef(Constants.R_HEADS, target.trim()),
	) {
		if (remotes.isEmpty()) {
			Label(stringResource(R.string.git_error_no_remote), maxLines = 3)
			Link(stringResource(R.string.git_define_remote)) { viewModel.open(GitDialog.Remotes) }
			return@GitDialogFrame
		}
		Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
			Label(dialog.branch, Modifier.weight(1f, fill = false), GitTheme.title)
			Label("→", color = GitTheme.colors.secondary)
			ComboBox(remote, remotes, { it }, Modifier.weight(1f, fill = false)) { remote = it }
			Label(":")
			TextInput(target, { target = it.replace(' ', '-') }, Modifier.weight(1.4f))
		}
		if (isNew) Label(stringResource(R.string.git_new_remote_branch), style = GitTheme.small, color = GitTheme.colors.added)
		if (remote !in remotes) return@GitDialogFrame
		LoadedAnew(
			key = shown,
			viewModel = viewModel,
			load = { viewModel.previewPush(dialog.upTo?.hash ?: (Constants.R_HEADS + dialog.branch), remote, target.trim()).getOrThrow() },
		) { loaded ->
			LaunchedEffect(loaded) { preview = loaded }
			var commits by remember(loaded) { mutableStateOf(loaded.commits) }
			if (commits.isEmpty()) {
				Label(stringResource(R.string.git_no_commits_to_push), style = GitTheme.small)
				return@LoadedAnew
			}
			LazyColumn(Modifier.heightIn(max = 220.dp)) {
				items(commits, key = { it.hash }) { commit ->
					Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
						Icon(GitIcons.Commit)
						Label(commit.subject, Modifier.weight(1f).padding(horizontal = 8.dp))
						Label(commit.shortHash, style = GitTheme.small)
					}
				}
				if (commits.size < loaded.count) {
					item {
						ProgressBar(null, Modifier.fillMaxWidth())
						// At the end of the list. After a failure it is tried again when the user comes back here
						LaunchedEffect(commits.size) {
							viewModel.olderToPush(loaded, commits.size).onSuccess { commits = commits + it }
						}
					}
				}
			}
			val others = loaded.count - commits.size
			if (others > 0) Label(pluralStringResource(R.plurals.git_push_others, others, others), maxLines = 2)
		}
		CheckBox(stringResource(R.string.git_push_tags), tags) { tags = it }
		CheckBox(stringResource(R.string.git_force_push) + " (--force-with-lease)", force) { force = it }
	}
}

@Composable
private fun ResetDialog(
	dialog: GitDialog.Reset,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	var mode by rememberSaveable { mutableStateOf(ResetMode.MIXED) }
	GitDialogFrame(
		title = stringResource(R.string.git_reset),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_reset_action),
		onConfirm = {
			onDismiss()
			viewModel.reset(dialog, mode)
		},
	) {
		Label("${dialog.branch?.name ?: dialog.head?.take(8) ?: Constants.HEAD} → ${dialog.commit.shortHash}  ${dialog.commit.subject}", maxLines = 2)
		Column {
			RadioButton(stringResource(R.string.git_reset_soft_name), mode == ResetMode.SOFT, explanation = stringResource(R.string.git_reset_soft)) { mode = ResetMode.SOFT }
			RadioButton(stringResource(R.string.git_reset_mixed_name), mode == ResetMode.MIXED, explanation = stringResource(R.string.git_reset_mixed)) { mode = ResetMode.MIXED }
			RadioButton(stringResource(R.string.git_reset_hard_name), mode == ResetMode.HARD, explanation = stringResource(R.string.git_reset_hard)) { mode = ResetMode.HARD }
		}
	}
}

@Composable
private fun RemotesDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var editing by remember { mutableStateOf<GitRemote?>(null) }
	var adding by rememberSaveable { mutableStateOf(false) }
	GitDialogFrame(
		title = stringResource(R.string.git_remotes),
		onDismiss = onDismiss,
		confirm = null,
		onConfirm = {},
		dismiss = stringResource(R.string.git_close),
		buttons = { GitButton(stringResource(R.string.git_add_remote)) { adding = true } },
	) {
		if (state.remotes.isEmpty()) Label(stringResource(R.string.git_no_remotes), style = GitTheme.small)
		for (remote in state.remotes) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Column(Modifier.weight(1f)) {
					Label(remote.name, style = GitTheme.title)
					Label(remote.fetchUrl, style = GitTheme.small, maxLines = 2)
				}
				ToolButton(GitIcons.Edit, stringResource(R.string.git_edit_remote)) { editing = remote }
				ToolButton(GitIcons.Delete, stringResource(R.string.git_remove)) { viewModel.removeRemote(remote.name) }
			}
		}
	}
	if (adding || editing != null) {
		RemoteDialog(viewModel, state, editing) {
			adding = false
			editing = null
		}
	}
}

@Composable
private fun RemoteDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	remote: GitRemote?,
	onDismiss: () -> Unit,
) {
	var name by rememberSaveable { mutableStateOf(remote?.name ?: if (state.remotes.isEmpty()) "origin" else "") }
	var url by rememberSaveable { mutableStateOf(remote?.fetchUrl.orEmpty()) }
	val isTaken = remote == null && state.remotes.any { it.name == name }
	GitDialogFrame(
		title = stringResource(if (remote == null) R.string.git_add_remote else R.string.git_edit_remote),
		onDismiss = onDismiss,
		confirm = stringResource(android.R.string.ok),
		onConfirm = {
			onDismiss()
			viewModel.saveRemote(remote?.name, name, url.trim())
		},
		canConfirm = isValidRef(Constants.R_REMOTES, name) && !isTaken && url.isNotBlank(),
	) {
		Field(stringResource(R.string.git_name)) {
			if (remote == null) TextInput(name, { name = it.trim() }, Modifier.fillMaxWidth(), isError = isTaken) else Label(name)
		}
		Field("URL") { TextInput(url, { url = it }, Modifier.fillMaxWidth(), "https://github.com/user/project.git") }
	}
}

@Composable
private fun CredentialsDialog(
	dialog: GitDialog.Credentials,
	onDismiss: () -> Unit,
) {
	var username by remember { mutableStateOf("") }
	var token by remember { mutableStateOf("") }
	GitDialogFrame(
		title = stringResource(R.string.git_credentials_title),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_log_in),
		onConfirm = {
			onDismiss()
			dialog.retry(GitCredentials(username.trim(), token.trim()))
		},
		canConfirm = username.isNotBlank() && token.isNotBlank(),
	) {
		Label(
			stringResource(if (dialog.rejected) R.string.repo_authorization_error else R.string.git_credentials_message),
			color = if (dialog.rejected) GitTheme.colors.error else GitTheme.colors.foreground,
			maxLines = 4,
		)
		Field(stringResource(R.string.git_server)) { Label(dialog.server, maxLines = 3) }
		Field(stringResource(R.string.git_username)) { TextInput(username, { username = it }, Modifier.fillMaxWidth()) }
		Field(stringResource(R.string.git_token)) { TextInput(token, { token = it }, Modifier.fillMaxWidth(), isPassword = true) }
	}
}

@Composable
private fun IdentityDialog(
	dialog: GitDialog.Identity,
	onDismiss: () -> Unit,
) {
	var name by rememberSaveable { mutableStateOf(GitPreferences.userName.orEmpty()) }
	var email by rememberSaveable { mutableStateOf(GitPreferences.userEmail.orEmpty()) }
	GitDialogFrame(
		title = stringResource(R.string.git_identity_title),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_set_and_commit),
		onConfirm = {
			GitPreferences.userName = name.trim()
			GitPreferences.userEmail = email.trim()
			onDismiss()
			dialog.retry()
		},
		canConfirm = name.isNotBlank() && email.isNotBlank(),
	) {
		Field(stringResource(R.string.git_name)) { TextInput(name, { name = it }, Modifier.fillMaxWidth()) }
		Field(stringResource(R.string.git_email)) { TextInput(email, { email = it }, Modifier.fillMaxWidth()) }
	}
}

@Composable
private fun StashDialog(
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	var message by rememberSaveable { mutableStateOf("") }
	val hasTracked = state.status.changes.isNotEmpty()
	var includeUntracked by rememberSaveable { mutableStateOf(!hasTracked) }
	GitDialogFrame(
		title = stringResource(R.string.git_stash_changes),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_stash),
		onConfirm = {
			onDismiss()
			viewModel.stash(message.trim(), includeUntracked)
		},
		canConfirm = (hasTracked || includeUntracked) && state.head != null,
	) {
		Field(stringResource(R.string.git_message_optional)) { TextInput(message, { message = it }, Modifier.fillMaxWidth()) }
		CheckBox(stringResource(R.string.git_include_untracked), includeUntracked) { includeUntracked = it }
	}
}

@Composable
private fun LocalChangesDialog(
	dialog: GitDialog.LocalChanges,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	GitDialogFrame(
		title = stringResource(R.string.git_local_changes_title),
		onDismiss = onDismiss,
		confirm = if (dialog.smart == null) stringResource(R.string.git_stash_changes) else stringResource(R.string.git_smart_checkout),
		onConfirm = {
			onDismiss()
			dialog.smart?.invoke() ?: viewModel.open(GitDialog.Stash)
		},
		buttons = {
			dialog.force?.let { force ->
				GitButton(stringResource(R.string.git_force_checkout)) {
					onDismiss()
					force()
				}
			}
		},
	) {
		// All of them, as they can be lost
		Message(stringResource(R.string.git_local_changes_message, dialog.paths.joinToString("\n")), Int.MAX_VALUE)
		if (dialog.smart != null) Label(stringResource(R.string.git_smart_checkout_hint), style = GitTheme.small, maxLines = 6)
	}
}

@Composable
private fun RemoteHasMoreDialog(
	dialog: GitDialog.RemoteHasMore,
	viewModel: GitViewModel,
	state: GitUiState,
	onDismiss: () -> Unit,
) {
	// Only what is checked out can be merged into
	val canUpdate = state.branch?.name == dialog.request.branch
	GitDialogFrame(
		title = stringResource(R.string.git_push_rejected),
		onDismiss = onDismiss,
		confirm = if (canUpdate) stringResource(R.string.git_merge) else null,
		onConfirm = {
			onDismiss()
			viewModel.updateAndPush(dialog.request, rebase = false)
		},
		buttons = {
			if (canUpdate) {
				GitButton(stringResource(R.string.git_rebase)) {
					onDismiss()
					viewModel.updateAndPush(dialog.request, rebase = true)
				}
			}
		},
	) { Message(stringResource(R.string.git_push_rejected_message)) }
}

@Composable
private fun ApplyPatchDialog(
	dialog: GitDialog.ApplyPatch,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	val patch = dialog.text
	val colors = GitTheme.colors
	GitDialogFrame(
		title = stringResource(R.string.git_apply_patch),
		onDismiss = onDismiss,
		confirm = stringResource(R.string.git_apply),
		onConfirm = {
			onDismiss()
			// Spaces at the end are of the last line. A binary patch ends with an empty line
			viewModel.applyPatch(patch.trimEnd('\n', '\r') + if ("\nGIT binary patch" in patch) "\n\n" else "\n")
		},
		canConfirm = patch.isNotBlank(),
	) {
		TextInput(
			patch,
			{ dialog.text = it },
			Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
			stringResource(R.string.git_paste_patch),
			singleLine = false,
			textStyle = GitTheme.code,
			transformation = remember(colors) { PatchColors(colors) },
		)
	}
}

/** Puts the colors of a patch behind its lines. */
internal class PatchColors(
	private val colors: GitColors,
) : VisualTransformation {
	override fun filter(text: AnnotatedString): TransformedText {
		val lines = text.text.split("\n")
		val kinds = PatchLines.kindsOf(lines)
		val colored =
			buildAnnotatedString {
				append(text)
				var start = 0
				lines.forEachIndexed { i, line ->
					colors.of(kinds[i])?.let { addStyle(SpanStyle(background = it), start, start + line.length) }
					start += line.length + 1
				}
			}
		return TransformedText(colored, OffsetMapping.Identity)
	}
}
