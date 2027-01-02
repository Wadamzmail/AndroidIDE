package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.EditorGitMarks

/** Above an editor whose text has conflicts: goes through them, and takes a side of the one at the cursor. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConflictBar(marks: EditorGitMarks) {
	val conflicts = marks.conflicts
	val conflict = conflicts.getOrNull(marks.current) ?: return
	Column(Modifier.fillMaxWidth().background(GitTheme.colors.warningBackground)) {
		Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
			Label(stringResource(R.string.git_conflict_number, marks.current + 1, conflicts.size), Modifier.weight(1f), maxLines = 2)
			ToolButton(GitIcons.Up, stringResource(R.string.git_previous_conflict), onClick = marks::goToPrevious)
			ToolButton(GitIcons.Down, stringResource(R.string.git_next_conflict), onClick = marks::goToNext)
		}
		FlowRow(
			Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
			verticalArrangement = Arrangement.spacedBy(4.dp),
		) {
			// The names in the text itself, as which side is that of the user depends on the operation
			GitButton(stringResource(R.string.git_accept_side, conflict.oursLabel)) { marks.accept(conflict, ours = true, theirs = false) }
			GitButton(stringResource(R.string.git_accept_side, conflict.theirsLabel)) { marks.accept(conflict, ours = false, theirs = true) }
			GitButton(stringResource(R.string.git_accept_both)) { marks.accept(conflict, ours = true, theirs = true) }
		}
		HorizontalLine()
	}
}
