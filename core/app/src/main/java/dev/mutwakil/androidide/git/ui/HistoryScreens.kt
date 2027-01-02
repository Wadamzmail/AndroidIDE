package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.ChangeRow
import dev.mutwakil.androidide.git.ChangeTree
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.GitRepository
import dev.mutwakil.androidide.git.core.models.BlameLine
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.FileRevision
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.RebaseStep
import java.text.DateFormat
import java.util.Date

/** Like [Loaded] in a dialog, but what was read for another [key] is not shown while this one is read. */
@Composable
internal fun <T : Any> LoadedAnew(
	key: Any,
	viewModel: GitViewModel,
	load: suspend GitRepository.() -> T,
	content: @Composable (T) -> Unit,
) {
	key(key) { Loaded(key, viewModel, load, isScreen = false, content = content) }
}

/**
 * Shows what [load] gives, or that it is still at work, or why it failed, with a button to try again.
 *
 * @param isScreen Whether it has a whole screen, and not a part of a list or of a dialog.
 * @param readsFiles See [GitViewModel.query].
 */
@Composable
internal fun <T : Any> Loaded(
	key: Any,
	viewModel: GitViewModel,
	load: suspend GitRepository.() -> T,
	isScreen: Boolean = true,
	readsFiles: Boolean = false,
	content: @Composable (T) -> Unit,
) {
	var attempt by remember { mutableIntStateOf(0) }
	val result by produceState<Result<T>?>(null, key, attempt) {
		// Another attempt shows that it is at work, and not the last error
		if (value?.isFailure == true) value = null
		value = viewModel.query(readsFiles, load)
	}
	val shown = result
	val error = shown?.exceptionOrNull()
	when {
		shown == null -> {
			ProgressBar(null, Modifier.fillMaxWidth())
		}

		error == null -> {
			content(shown.getOrThrow())
		}

		else -> {
			val message = viewModel.describe(error).get(LocalContext.current)
			if (isScreen) {
				CenteredText(message, Modifier.fillMaxSize()) { GitButton(stringResource(R.string.retry)) { attempt++ } }
			} else {
				Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
					Text(message, style = GitTheme.small, color = GitTheme.colors.error)
					Link(stringResource(R.string.retry)) { attempt++ }
				}
			}
		}
	}
}

/** The commits that changed a file. A tap compares one with the one before it. */
@Composable
fun FileHistoryScreen(
	path: String,
	viewModel: GitViewModel,
	host: GitHost,
	onDismiss: () -> Unit,
) {
	GitScreen(stringResource(R.string.git_history_of, path.substringAfterLast('/')), onDismiss) {
		Loaded(path, viewModel, { history.fileHistory(path) }) { revisions ->
			if (revisions.isEmpty()) {
				CenteredText(stringResource(R.string.no_commit_history), Modifier.fillMaxSize())
				return@Loaded
			}
			LazyColumn(Modifier.fillMaxSize()) {
				itemsIndexed(revisions, key = { _, it -> it.commit.hash }) { index, revision ->
					RevisionRow(viewModel, host, path, revision, revisions.getOrNull(index + 1))
				}
			}
		}
	}
}

@Composable
private fun RevisionRow(
	viewModel: GitViewModel,
	host: GitHost,
	path: String,
	revision: FileRevision,
	previous: FileRevision?,
) {
	val commit = revision.commit
	val resources = LocalResources.current
	var menu by remember { mutableStateOf(false) }

	fun showDiff() = viewModel.openRevision(revision, previous)

	Box {
		SelectableRow(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp), onLongClick = { menu = true }, onClick = ::showDiff) {
			Column(Modifier.weight(1f)) {
				Label(commit.subject)
				Label("${commit.shortHash}  ${commit.authorName}  ${shortDate(commit.timestamp)}", style = GitTheme.small)
				if (revision.path != path) Label(revision.path, style = GitTheme.small)
			}
		}
		Menu(menu, { menu = false }) {
			listOf(
				MenuItem.Action(resources.getString(R.string.git_show_diff), GitIcons.Diff, onClick = ::showDiff),
				MenuItem.Action(resources.getString(R.string.git_compare_with_local)) {
					val change = FileChange(path, ChangeType.MODIFIED, revision.path.takeIf { it != path })
					viewModel.open(GitDialog.Diff(DiffRequest(path, listOf(change), 0, GitVersion.Commit(commit.hash), GitVersion.WorkTree)))
				},
				MenuItem.Action(resources.getString(R.string.git_get_version)) { viewModel.restoreVersion(revision.path, commit) },
				MenuItem.Action(resources.getString(R.string.git_copy_revision), GitIcons.Copy) { host.copy(commit.hash) },
			)
		}
	}
}

/** The lines of a file, each with who changed it last. The newer a change, the stronger its color. */
@Composable
fun BlameScreen(
	path: String,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	GitScreen(stringResource(R.string.git_annotate) + ": " + path.substringAfterLast('/'), onDismiss) {
		var chosen by remember { mutableStateOf<BlameLine?>(null) }
		Loaded(path, viewModel, { history.blame(path) }, readsFiles = true) { lines ->
			val times = remember(lines) { lines.filter { it.hash != null }.map { it.timestamp }.distinct().sorted() }
			val colors = GitTheme.colors
			val dates = remember { DateFormat.getDateInstance(DateFormat.SHORT) }
			Column(Modifier.fillMaxSize()) {
				LeftToRight {
					LazyColumn(Modifier.weight(1f).background(colors.content)) {
						items(lines, key = { it.number }) { line ->
							val age = if (line.hash == null || times.size < 2) 1f else times.binarySearch(line.timestamp).coerceAtLeast(0) / (times.size - 1f)
							Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable { chosen = line }) {
								val background = if (line.hash == null) Color.Transparent else lerp(colors.content, colors.selection, 0.15f + 0.85f * age)
								Row(Modifier.width(132.dp).fillMaxHeight().background(background).padding(horizontal = 6.dp)) {
									if (line.hash != null) {
										Label(dates.format(Date(line.timestamp)), style = GitTheme.small)
										Label(" " + line.author, style = GitTheme.small)
									}
								}
								Label("${line.number}", Modifier.widthIn(min = 30.dp).padding(horizontal = 4.dp), GitTheme.code, colors.lineNumber)
								Text(line.text.replace("\t", "    "), Modifier.weight(1f), style = GitTheme.code)
							}
						}
					}
				}
				chosen?.let { line ->
					HorizontalLine()
					Column(Modifier.fillMaxWidth().padding(12.dp)) {
						if (line.hash == null) {
							Label(stringResource(R.string.git_not_committed))
						} else {
							Label(line.summary, maxLines = 3)
							Label("${line.hash!!.take(8)}  ${line.author}  ${shortDate(line.timestamp)}", style = GitTheme.small)
						}
					}
				}
			}
		}
	}
}

/** The files that two versions have different. */
@Composable
fun CompareScreen(
	dialog: GitDialog.Compare,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	val title = dialog.title.get(LocalContext.current)
	GitScreen(title, onDismiss) {
		Loaded(dialog, viewModel, { history.changes(dialog.from, dialog.to) }, readsFiles = GitVersion.WorkTree in listOf(dialog.from, dialog.to)) { changes ->
			if (changes.isEmpty()) {
				CenteredText(stringResource(R.string.git_same_contents), Modifier.fillMaxSize())
				return@Loaded
			}
			var collapsed by remember { mutableStateOf(emptySet<String>()) }
			val rows = remember(changes, collapsed) { ChangeTree.filesOf("compare", changes, byDirectory = true, collapsed) }
			LazyColumn(Modifier.fillMaxSize()) {
				items(rows, key = { it.key }) { row ->
					fun toggle() {
						collapsed = if (row.isCollapsed) collapsed - row.key else collapsed + row.key
					}
					SelectableRow(
						RowModifier,
						onClick = {
							if (row.kind == ChangeRow.Kind.FILE) {
								viewModel.open(GitDialog.Diff(DiffRequest(title, changes, changes.indexOf(row.change), dialog.from, dialog.to)))
							} else {
								toggle()
							}
						},
					) {
						Expander(row, ::toggle)
						ChangeRowContent(row, showDirectory = false, ::toggle)
					}
				}
			}
		}
	}
}

/** Lets the user reorder, change and drop the commits of an interactive rebase. */
@Composable
fun RebaseEditor(
	dialog: GitDialog.RebaseEditor,
	viewModel: GitViewModel,
	onDismiss: () -> Unit,
) {
	val plan by dialog.plan.collectAsStateWithLifecycle()
	val editing by dialog.editing.collectAsStateWithLifecycle()
	val task by viewModel.task.collectAsStateWithLifecycle()
	GitScreen(stringResource(R.string.git_interactive_rebase), onDismiss, actions = {
		GitButton(stringResource(R.string.git_start_rebasing), primary = true, enabled = plan.isValid && plan.steps != dialog.steps && task == null) {
			viewModel.rebaseInteractively(dialog)
		}
	}) {
		Label(
			stringResource(if (plan.isValid) R.string.git_rebase_hint else R.string.git_rebase_first_squashed),
			Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
			GitTheme.small,
			if (plan.isValid) GitTheme.colors.secondary else GitTheme.colors.error,
			maxLines = 4,
		)
		HorizontalLine()
		LazyColumn(Modifier.fillMaxSize()) {
			itemsIndexed(plan.steps, key = { _, it -> it.commit.hash }) { index, step ->
				RebaseStepRow(
					step = step,
					isFirst = index == 0,
					isLast = index == plan.steps.lastIndex,
					onAction = { viewModel.setRebaseAction(dialog, index, it) },
					onMove = { viewModel.moveRebaseStep(dialog, index, index + it) },
				)
			}
		}
	}
	editing?.let { index ->
		val step = plan.steps[index]
		MessageDialog(
			title = stringResource(R.string.git_edit_commit_message),
			message = step.message ?: plan.defaultMessage(index),
			onDismiss = { viewModel.setRebaseMessage(dialog, null) },
		) { viewModel.setRebaseMessage(dialog, it) }
	}
}

@Composable
private fun RebaseStepRow(
	step: RebaseStep,
	isFirst: Boolean,
	isLast: Boolean,
	onAction: (RebaseAction) -> Unit,
	onMove: (Int) -> Unit,
) {
	val resources = LocalResources.current
	val dropped = step.action == RebaseAction.DROP
	Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
		ComboBox(step.action, RebaseAction.entries, { resources.getString(it.label) }, Modifier.width(104.dp), onChange = onAction)
		Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
			Label(
				step.message?.lineSequence()?.first() ?: step.commit.subject,
				style = GitTheme.text.copy(textDecoration = if (dropped) TextDecoration.LineThrough else null),
				color = if (dropped) GitTheme.colors.disabled else GitTheme.colors.foreground,
			)
			Label("${step.commit.shortHash}  ${step.commit.authorName}", style = GitTheme.small)
		}
		ToolButton(GitIcons.Up, stringResource(R.string.git_move_up), enabled = !isFirst) { onMove(-1) }
		ToolButton(GitIcons.Down, stringResource(R.string.git_move_down), enabled = !isLast) { onMove(1) }
	}
	HorizontalLine()
}

private val RebaseAction.label: Int
	get() =
		when (this) {
			RebaseAction.PICK -> R.string.git_pick
			RebaseAction.REWORD -> R.string.git_reword
			RebaseAction.EDIT -> R.string.git_stop_to_edit
			RebaseAction.SQUASH -> R.string.git_squash
			RebaseAction.FIXUP -> R.string.git_fixup
			RebaseAction.DROP -> R.string.git_drop
		}
