package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.git.ChangeRow

fun iconOf(path: String): GitIcon =
	when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
		"java" -> GitIcons.FileJava
		"kt" -> GitIcons.FileKotlin
		"kts", "gradle" -> if (path.endsWith(".gradle") || path.endsWith(".gradle.kts")) GitIcons.FileGradle else GitIcons.FileKotlin
		"xml", "html", "svg" -> GitIcons.FileXml
		"json" -> GitIcons.FileJson
		"md" -> GitIcons.FileMarkdown
		"png", "jpg", "jpeg", "webp", "gif", "ico" -> GitIcons.FileImage
		"txt", "log", "properties", "pro", "toml", "yml", "yaml" -> GitIcons.FileText
		else -> GitIcons.FileAnyType
	}

/** What a row of a tree of changes shows after its check box. */
@Composable
fun RowScope.ChangeRowContent(
	row: ChangeRow,
	showDirectory: Boolean,
	onToggle: () -> Unit,
) {
	val colors = GitTheme.colors
	if (row.kind == ChangeRow.Kind.FILE) {
		val change = row.change
		Icon(iconOf(change.path))
		Spacer(Modifier.width(6.dp))
		Label(
			row.label,
			Modifier.weight(1f, fill = false),
			color = colors.of(change.type),
		)
		val oldPath = change.oldPath
		val note =
			when {
				oldPath != null -> stringResource(R.string.git_renamed_from, oldPath)
				showDirectory -> change.path.substringBeforeLast('/', "")
				else -> ""
			}
		if (note.isNotEmpty()) {
			Spacer(Modifier.width(8.dp))
			Label(note, Modifier.weight(1f), GitTheme.small)
		}
		return
	}
	if (row.kind == ChangeRow.Kind.DIRECTORY) {
		Icon(GitIcons.Folder)
		Spacer(Modifier.width(6.dp))
	}
	val style = if (row.kind == ChangeRow.Kind.GROUP) GitTheme.text.copy(fontWeight = FontWeight.SemiBold) else GitTheme.text
	Label(row.label, Modifier.weight(1f, fill = false).clickable(onClick = onToggle), style)
	Spacer(Modifier.width(8.dp))
	Label(pluralStringResource(R.plurals.git_files, row.changes.size, row.changes.size), style = GitTheme.small)
}

/** The arrow that opens and closes a row, or the room that it takes. */
@Composable
fun Expander(
	row: ChangeRow,
	onToggle: () -> Unit,
) {
	Spacer(Modifier.width(12.dp * row.depth))
	if (row.kind == ChangeRow.Kind.FILE) {
		Spacer(Modifier.width(28.dp))
		return
	}
	Box(
		Modifier
			.size(28.dp)
			.clickable(
				onClickLabel = stringResource(if (row.isCollapsed) R.string.git_expand else R.string.git_collapse),
				role = Role.Button,
				onClick = onToggle,
			),
		contentAlignment = Alignment.Center,
	) {
		Icon(if (row.isCollapsed) GitIcons.ChevronRight else GitIcons.ChevronDown)
	}
}

val RowModifier = Modifier.heightIn(min = 36.dp).padding(end = 8.dp)
