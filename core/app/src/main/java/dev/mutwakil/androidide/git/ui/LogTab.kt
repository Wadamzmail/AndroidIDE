package dev.mutwakil.androidide.git.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.ChangeRow
import dev.mutwakil.androidide.git.ChangeTree
import dev.mutwakil.androidide.git.CommitDetails
import dev.mutwakil.androidide.git.DiffRequest
import dev.mutwakil.androidide.git.GitDialog
import dev.mutwakil.androidide.git.GitUiState
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.LogUiState
import dev.mutwakil.androidide.git.UiText
import dev.mutwakil.androidide.git.core.graph.GraphRow
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitRef
import dev.mutwakil.androidide.git.core.models.GitRefKind
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogEntry
import dev.mutwakil.androidide.git.core.models.LogQuery
import kotlinx.coroutines.delay
import org.eclipse.jgit.lib.Constants
import java.util.Date
import java.util.concurrent.TimeUnit

/** More lanes than this are not drawn, as the messages need the room. */
private const val MAX_LANES = 8
private val LaneWidth = 14.dp

@Composable
fun LogTab(
	viewModel: GitViewModel,
	state: GitUiState,
	host: GitHost,
	modifier: Modifier = Modifier,
) {
	val log by viewModel.logState.collectAsStateWithLifecycle()
	LaunchedEffect(viewModel) { viewModel.showLog() }

	Column(modifier) {
		LogFilters(viewModel, state, log)
		HorizontalLine()
		BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
			val width = maxWidth
			val isWide = width >= 600.dp
			var share by rememberSaveable { mutableFloatStateOf(0.5f) }
			val height = constraints.maxHeight
			val details = log.details
			if (isWide) {
				Row(Modifier.fillMaxSize()) {
					LogList(viewModel, state, log, host, Modifier.weight(1f).fillMaxHeight())
					Box(Modifier.width(1.dp).fillMaxHeight().background(GitTheme.colors.separator))
					Box(Modifier.width(width * 0.42f).fillMaxHeight()) {
						if (details == null) CenteredText(stringResource(R.string.git_select_commit), Modifier.fillMaxSize()) else Details(viewModel, details, host)
					}
				}
			} else {
				Column(Modifier.fillMaxSize()) {
					LogList(viewModel, state, log, host, Modifier.weight(if (details == null) 1f else 1f - share).fillMaxWidth())
					if (details != null) {
						// The line between the two can be dragged
						Box(
							Modifier
								.fillMaxWidth()
								.height(14.dp)
								.draggable(
									rememberDraggableState { delta -> if (height > 0) share = (share - delta / height).coerceIn(0.2f, 0.8f) },
									Orientation.Vertical,
								).background(GitTheme.colors.background),
							contentAlignment = Alignment.Center,
						) {
							HorizontalLine()
							Box(Modifier.size(32.dp, 3.dp).background(GitTheme.colors.border))
						}
						Details(viewModel, details, host, Modifier.weight(share).fillMaxWidth())
					}
				}
			}
		}
	}
}

@Composable
private fun LogFilters(
	viewModel: GitViewModel,
	state: GitUiState,
	log: LogUiState,
) {
	val query = log.query
	var text by rememberSaveable { mutableStateOf(query.text) }
	var chooser by remember { mutableStateOf<String?>(null) }

	// Of the query as it is now. What a menu or a dialog was opened with can be outdated
	fun change(edit: (LogQuery) -> LogQuery) = viewModel.setLogQuery(edit(viewModel.logState.value.query))

	LaunchedEffect(text) {
		delay(400)
		change { latest -> latest.copy(text = text) }
	}

	Row(
		Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(2.dp),
	) {
		TextInput(
			text,
			{ text = it },
			Modifier.width(170.dp),
			placeholder = stringResource(R.string.git_text_or_hash),
			icon = GitIcons.Search,
			imeAction = ImeAction.Search,
			onImeAction = { change { latest -> latest.copy(text = text) } },
		)
		FilterChip(
			stringResource(R.string.git_branch),
			query.refs.firstOrNull()?.let { if (it == "HEAD") "HEAD" else it.removePrefix("refs/heads/").removePrefix("refs/remotes/") },
			{ change { latest -> latest.copy(refs = emptyList()) } },
		) { chooser = "branch" }
		FilterChip(
			stringResource(R.string.git_user),
			query.author.ifBlank { null },
			{ change { latest -> latest.copy(author = "") } },
		) { chooser = "user" }
		Box {
			FilterChip(
				stringResource(R.string.git_date),
				query.since?.let { DateFormat.getDateFormat(LocalContext.current).format(Date(it)) },
				{ change { latest -> latest.copy(since = null) } },
			) { chooser = "date" }
			val resources = LocalResources.current
			Menu(chooser == "date", { if (chooser == "date") chooser = null }) {
				listOf(R.string.git_last_24_hours to 1L, R.string.git_last_7_days to 7L, R.string.git_last_30_days to 30L).map { (name, days) ->
					MenuItem.Action(resources.getString(name)) {
						change { latest -> latest.copy(since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)) }
					}
				}
			}
		}
		FilterChip(
			stringResource(R.string.git_paths),
			query.path.ifBlank { null }?.substringAfterLast('/'),
			{ change { latest -> latest.copy(path = "") } },
		) { chooser = "path" }
		ToolButton(GitIcons.Refresh, stringResource(R.string.git_refresh)) { viewModel.reloadLog() }
	}

	when (chooser) {
		"branch" -> {
			ChooserDialog(
				title = stringResource(R.string.git_branch),
				values = { listOf(Constants.HEAD) + state.branches.map(state::revisionOf) },
				onDismiss = { chooser = null },
			) { name ->
				val ref = state.branches.firstOrNull { state.revisionOf(it) == name }?.fullName ?: name
				change { latest -> latest.copy(refs = listOf(ref)) }
			}
		}

		"user" -> {
			ChooserDialog(
				title = stringResource(R.string.git_user),
				values = { viewModel.query { history.authors() }.getOrDefault(emptyList()) },
				onDismiss = { chooser = null },
				allowsOther = true,
			) { change { latest -> latest.copy(author = it) } }
		}

		"path" -> {
			ChooserDialog(
				title = stringResource(R.string.git_paths),
				values = { emptyList() },
				onDismiss = { chooser = null },
				allowsOther = true,
				placeholder = "app/src/main",
			) { change { latest -> latest.copy(path = it) } }
		}
	}
}

@Composable
private fun LogList(
	viewModel: GitViewModel,
	state: GitUiState,
	log: LogUiState,
	host: GitHost,
	modifier: Modifier,
) {
	if (log.entries.isEmpty()) {
		val error = log.error
		when {
			error != null -> CenteredText(error, modifier)
			log.isLoading -> Column(modifier) { ProgressBar(null, Modifier.fillMaxWidth()) }
			else -> CenteredText(stringResource(if (log.query == LogQuery()) R.string.no_commit_history else R.string.git_no_commits_match), modifier)
		}
		return
	}
	val list = rememberLazyListState()
	val nearsEnd by remember(list) {
		derivedStateOf {
			val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
			last >= list.layoutInfo.totalItemsCount - 20
		}
	}
	LaunchedEffect(nearsEnd, log.entries.size, log.isLoading) { if (nearsEnd && !log.isLoading) viewModel.loadMoreLog() }

	val lanes = remember(log.entries) { log.entries.maxOf { it.graph?.laneCount ?: 0 }.coerceAtMost(MAX_LANES) }
	val actions = LogActions(viewModel, state, host)
	LazyColumn(modifier.background(GitTheme.colors.background), list) {
		items(log.entries, key = { it.commit.hash }) { entry ->
			CommitRow(entry, lanes, log, actions, viewModel)
		}
		if (log.isLoading) item { ProgressBar(null, Modifier.fillMaxWidth()) }
		log.error?.let { error ->
			item {
				Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
					Text(error, style = GitTheme.small, color = GitTheme.colors.error)
					Link(stringResource(R.string.retry)) { viewModel.reloadLog() }
				}
			}
		}
	}
}

@Composable
private fun CommitRow(
	entry: LogEntry,
	lanes: Int,
	log: LogUiState,
	actions: LogActions,
	viewModel: GitViewModel,
) {
	val commit = entry.commit
	val colors = GitTheme.colors
	val resources = LocalResources.current
	val isHead = entry.refs.any { it.kind == GitRefKind.HEAD }
	val isSelected = commit.hash in log.selection
	var menu by remember { mutableStateOf(false) }
	Box {
		SelectableRow(
			Modifier.height(IntrinsicSize.Min).heightIn(min = 48.dp),
			selected = isSelected,
			onLongClick = {
				if (!isSelected) viewModel.selectCommit(commit, toggle = log.selection.size > 1)
				menu = true
			},
			onClick = {
				// Once several are selected, a tap adds a commit or takes it out
				if (log.selection.size > 1) viewModel.selectCommit(commit, toggle = true) else viewModel.selectCommit(commit)
			},
		) {
			val graph = entry.graph
			if (graph != null) {
				CommitGraph(graph, lanes, isHead)
			} else {
				Spacer(Modifier.width(8.dp))
			}
			Column(Modifier.weight(1f).padding(vertical = 5.dp).padding(end = 8.dp)) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					Label(
						commit.subject,
						Modifier.weight(1f),
						GitTheme.text.copy(fontWeight = if (isHead) FontWeight.SemiBold else null),
						if (commit.isMerge) colors.secondary else colors.foreground,
					)
					Refs(entry.refs)
				}
				Row(verticalAlignment = Alignment.CenterVertically) {
					Label(commit.authorName, Modifier.weight(1f, fill = false), GitTheme.small)
					Label("  " + shortDate(commit.timestamp), style = GitTheme.small)
					if (!commit.hasBeenPushed) {
						Spacer(Modifier.width(6.dp))
						Icon(GitIcons.Push, Modifier.size(12.dp), stringResource(R.string.commit_not_pushed))
					}
				}
			}
		}
		Menu(menu, { menu = false }) { actions.menuOf(viewModel.logState.value, commit, resources::getString) }
	}
}

@Composable
private fun CommitGraph(
	row: GraphRow,
	lanes: Int,
	isHead: Boolean,
) {
	val colors = GitTheme.colors
	Canvas(Modifier.width(LaneWidth * lanes.coerceAtLeast(1) + 8.dp).fillMaxHeight()) {
		val laneWidth = LaneWidth.toPx()
		val stroke = 2.dp.toPx()
		val middle = size.height / 2

		fun x(lane: Int) = laneWidth * (lane.coerceAtMost(MAX_LANES - 1) + 0.5f) + 4.dp.toPx()

		fun color(number: Int) = colors.graph[number % colors.graph.size]
		for (line in row.top) drawLine(color(line.color), Offset(x(line.from), 0f), Offset(x(line.to), middle), stroke)
		for (line in row.bottom) drawLine(color(line.color), Offset(x(line.from), middle), Offset(x(line.to), size.height), stroke)
		val center = Offset(x(row.lane), middle)
		drawCircle(colors.background, 5.dp.toPx(), center)
		drawCircle(color(row.color), 4.dp.toPx(), center)
		if (isHead) drawCircle(color(row.color), 6.5.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
	}
}

/** The branches and tags at a commit: a label for each kind, as in Android Studio, and one or two names. */
@Composable
private fun Refs(refs: List<GitRef>) {
	if (refs.isEmpty()) return
	val named = refs.filter { it.kind != GitRefKind.HEAD }.ifEmpty { refs }
	Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
		Spacer(Modifier.width(6.dp))
		refs.map { it.kind }.distinct().forEach { RefIcon(it) }
		Label(named.first().name + if (named.size > 1) " +${named.size - 1}" else "", Modifier.padding(start = 2.dp), GitTheme.small)
	}
}

/** The label that Android Studio draws for a branch or a tag. */
@Composable
fun RefIcon(kind: GitRefKind) {
	val color = GitTheme.colors.of(kind)
	val hole = GitTheme.colors.background
	Canvas(Modifier.size(9.dp, 14.dp)) {
		val tip = size.width * 0.5f
		val path =
			Path().apply {
				moveTo(0f, size.height * 0.3f)
				lineTo(tip, 0f)
				lineTo(size.width, size.height * 0.3f)
				lineTo(size.width, size.height)
				lineTo(0f, size.height)
				close()
			}
		drawPath(path, color)
		drawCircle(hole, size.width * 0.16f, Offset(tip, size.height * 0.4f))
	}
}

/** The files and the message of the selected commit. */
@Composable
private fun Details(
	viewModel: GitViewModel,
	details: CommitDetails,
	host: GitHost,
	modifier: Modifier = Modifier,
) {
	val commit = details.commit
	var collapsed by remember(commit.hash) { mutableStateOf(emptySet<String>()) }
	val rows = remember(details, collapsed) { ChangeTree.filesOf(commit.hash, details.changes, byDirectory = true, collapsed) }

	fun showDiff(row: ChangeRow) {
		val index = details.changes.indexOfFirst { it.path == row.changes.first().path }
		viewModel.open(GitDialog.Diff(DiffRequest(commit.shortHash, details.changes, index, details.parent, GitVersion.Commit(commit.hash))))
	}

	LazyColumn(modifier.fillMaxSize().background(GitTheme.colors.content)) {
		item {
			Row(verticalAlignment = Alignment.Top) {
				SelectionContainer(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
					Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
						Text(commit.message, style = GitTheme.text)
						Text("${commit.shortHash}  ${commit.authorName} <${commit.authorEmail}>", style = GitTheme.small)
						Text(shortDate(commit.timestamp), style = GitTheme.small)
					}
				}
				ToolButton(GitIcons.Close, stringResource(R.string.git_close)) { viewModel.clearSelection() }
			}
			HorizontalLine()
		}
		items(rows, key = { it.key }) { row ->
			CommittedFileRow(viewModel, commit, row, host, { collapsed = if (row.isCollapsed) collapsed - row.key else collapsed + row.key }) { showDiff(row) }
		}
	}
}

@Composable
private fun CommittedFileRow(
	viewModel: GitViewModel,
	commit: GitCommit,
	row: ChangeRow,
	host: GitHost,
	onToggle: () -> Unit,
	onShowDiff: () -> Unit,
) {
	var menu by remember { mutableStateOf(false) }
	val resources = LocalResources.current
	Box {
		SelectableRow(
			RowModifier,
			onLongClick = { menu = row.kind == ChangeRow.Kind.FILE },
			onClick = { if (row.kind == ChangeRow.Kind.FILE) onShowDiff() else onToggle() },
		) {
			Expander(row, onToggle)
			ChangeRowContent(row, showDirectory = false, onToggle)
		}
		Menu(menu, { menu = false }) {
			val path = row.change.path
			listOf(
				MenuItem.Action(resources.getString(R.string.git_show_diff), GitIcons.Diff, onClick = onShowDiff),
				MenuItem.Action(resources.getString(R.string.git_compare_with_local)) {
					// Not the change that the commit made, which can have added the file or given it another name
					val change = FileChange(path, ChangeType.MODIFIED)
					viewModel.open(GitDialog.Diff(DiffRequest(path, listOf(change), 0, GitVersion.Commit(commit.hash), GitVersion.WorkTree)))
				},
				MenuItem.Action(resources.getString(R.string.git_jump_to_source), GitIcons.Edit) {
					viewModel.fileOf(path)?.let(host::openFile)
				},
				MenuItem.Action(resources.getString(R.string.git_get_version)) { viewModel.restoreVersion(path, commit) },
				MenuItem.Separator,
				MenuItem.Action(resources.getString(R.string.git_show_history), GitIcons.History) { viewModel.open(GitDialog.FileHistory(path)) },
				MenuItem.Action(resources.getString(R.string.git_copy_path), GitIcons.Copy) { host.copy(path) },
			)
		}
	}
}

/** What can be done with commits in the log. */
private class LogActions(
	private val viewModel: GitViewModel,
	private val state: GitUiState,
	private val host: GitHost,
) {
	fun menuOf(
		log: LogUiState,
		commit: GitCommit,
		string: (Int) -> String,
	): List<MenuItem> {
		val isIdle = state.status.state == GitOperationState.NONE
		// The oldest first, as they are applied
		val selected = log.selected.map { it.commit }.reversed()
		if (selected.size > 1) return menuOfSeveral(selected, isIdle, string)

		val isHead = commit.hash == state.head
		val entry = log.entries.firstOrNull { it.commit.hash == commit.hash }
		val branch = state.branch?.name
		return buildList {
			add(MenuItem.Header("${commit.shortHash}  ${commit.subject}"))
			add(MenuItem.Action(string(R.string.git_copy_revision), GitIcons.Copy) { host.copy(commit.hash) })
			add(
				MenuItem.Action(string(R.string.git_create_patch), GitIcons.Patch) {
					viewModel.createCommitPatch(commit)
				},
			)
			add(MenuItem.Action(string(R.string.git_cherry_pick), enabled = isIdle && !isHead) { viewModel.cherryPick(listOf(commit)) })
			add(MenuItem.Separator)
			entry
				?.refs
				.orEmpty()
				.filter { it.kind != GitRefKind.HEAD && !(it.kind == GitRefKind.LOCAL_BRANCH && it.name == branch) }
				.forEach { ref ->
					val prefix =
						when (ref.kind) {
							GitRefKind.TAG -> Constants.R_TAGS
							GitRefKind.REMOTE_BRANCH -> Constants.R_REMOTES
							else -> Constants.R_HEADS
						}
					add(MenuItem.Action("${string(R.string.git_checkout)} '${ref.name}'", enabled = isIdle) { viewModel.checkout(prefix + ref.name) })
				}
			add(MenuItem.Action(string(R.string.git_checkout_this_revision), enabled = isIdle && !isHead) { viewModel.checkout(commit.hash) })
			add(
				MenuItem.Action(string(R.string.git_compare_with_local)) {
					viewModel.open(
						GitDialog.Compare(
							UiText(R.string.git_compare_title, commit.shortHash, string(R.string.git_local)),
							GitVersion.Commit(commit.hash),
							GitVersion.WorkTree,
						),
					)
				},
			)
			add(MenuItem.Separator)
			add(MenuItem.Action(string(R.string.git_reset_branch_here), GitIcons.Revert, isIdle) { viewModel.open(GitDialog.Reset(commit, state.branch, state.head)) })
			add(MenuItem.Action(string(R.string.git_revert_commit), enabled = isIdle && commit.parentHashes.size == 1) { viewModel.revert(listOf(commit)) })
			add(MenuItem.Action(string(R.string.git_undo_commit_dots), enabled = isIdle && isHead) { viewModel.undoCommit(commit) })
			add(MenuItem.Separator)
			add(MenuItem.Action(string(R.string.git_edit_commit_message_dots), GitIcons.Edit, isIdle) { viewModel.open(GitDialog.Reword(commit, state.shown)) })
			add(MenuItem.Action(string(R.string.git_fixup_into_parent), enabled = isIdle && commit.parentHashes.size == 1) { viewModel.fixup(commit) })
			add(MenuItem.Action(string(R.string.git_drop_commit), GitIcons.Delete, isIdle) { viewModel.dropCommits(listOf(commit)) })
			add(MenuItem.Action(string(R.string.git_interactive_rebase_from_here), enabled = isIdle) { viewModel.openRebaseEditor(commit) })
			add(MenuItem.Separator)
			if (branch != null) {
				add(
					MenuItem.Action(string(R.string.git_push_up_to_here), GitIcons.Push, !commit.hasBeenPushed || state.branches.none { it.isRemote }) {
						viewModel.open(GitDialog.Push(branch, commit))
					},
				)
			}
			add(MenuItem.Action(string(R.string.git_new_branch_dots), GitIcons.Branch) { viewModel.open(GitDialog.NewBranch(commit.hash, commit.shortHash)) })
			add(MenuItem.Action(string(R.string.git_new_tag_dots)) { viewModel.open(GitDialog.NewTag(commit.hash, commit.shortHash)) })
			add(MenuItem.Separator)
			add(MenuItem.Action(string(R.string.git_select_several)) { viewModel.selectNext(commit) })
		}
	}

	private fun menuOfSeveral(
		commits: List<GitCommit>,
		isIdle: Boolean,
		string: (Int) -> String,
	): List<MenuItem> =
		buildList {
			add(MenuItem.Action(string(R.string.git_copy_revision), GitIcons.Copy) { host.copy(commits.joinToString(" ") { it.hash }) })
			if (commits.size == 2) {
				add(
					MenuItem.Action(string(R.string.git_compare_versions), GitIcons.Diff) {
						viewModel.open(
							GitDialog.Compare(
								UiText(R.string.git_compare_title, commits[0].shortHash, commits[1].shortHash),
								GitVersion.Commit(commits[0].hash),
								GitVersion.Commit(commits[1].hash),
							),
						)
					},
				)
			}
			add(MenuItem.Separator)
			add(MenuItem.Action(string(R.string.git_cherry_pick), enabled = isIdle) { viewModel.cherryPick(commits) })
			// The newest is reverted first
			add(MenuItem.Action(string(R.string.git_revert_commit), enabled = isIdle && commits.all { it.parentHashes.size == 1 }) { viewModel.revert(commits.reversed()) })
			add(MenuItem.Action(string(R.string.git_squash_dots), enabled = isIdle) { viewModel.openSquash() })
			add(MenuItem.Action(string(R.string.git_drop_commit), GitIcons.Delete, isIdle) { viewModel.dropCommits(commits) })
			add(MenuItem.Separator)
			add(MenuItem.Action(string(R.string.git_clear_selection)) { viewModel.clearSelection() })
		}
}
