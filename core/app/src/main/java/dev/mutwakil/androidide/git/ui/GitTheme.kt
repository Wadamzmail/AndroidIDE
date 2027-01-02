package dev.mutwakil.androidide.git.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.mutwakil.androidide.git.core.PatchLines
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.GitRefKind

/** The colors of the light and the dark theme of Android Studio. */
@Immutable
data class GitColors(
	val isDark: Boolean,
	/** Of tool windows and dialogs. */
	val background: Color,
	/** Of editors, and of the inside of text fields. */
	val content: Color,
	val foreground: Color,
	val secondary: Color,
	val disabled: Color,
	val separator: Color,
	val border: Color,
	val hover: Color,
	val selection: Color,
	val accent: Color,
	val link: Color,
	val error: Color,
	val warning: Color,
	val warningBackground: Color,
	val added: Color,
	val modified: Color,
	val deleted: Color,
	val untracked: Color,
	val conflict: Color,
	val diffAdded: Color,
	val diffAddedStrong: Color,
	val diffModified: Color,
	val diffModifiedStrong: Color,
	val diffDeleted: Color,
	/** Behind the deleted lines of a patch. */
	val patchDeleted: Color,
	val lineNumber: Color,
	val head: Color,
	val localBranch: Color,
	val remoteBranch: Color,
	val otherRef: Color,
	/** Behind the commits of the current branch in the log. */
	val currentBranchRow: Color,
	val graph: List<Color>,
) {
	fun of(type: ChangeType): Color =
		when (type) {
			ChangeType.ADDED -> added
			ChangeType.MODIFIED, ChangeType.RENAMED -> modified
			ChangeType.DELETED -> deleted
			ChangeType.UNTRACKED -> untracked
			ChangeType.CONFLICTED -> conflict
		}

	/** Behind a line of a patch. */
	fun of(kind: PatchLines.Kind): Color? =
		when (kind) {
			PatchLines.Kind.ADDED -> diffAdded
			PatchLines.Kind.DELETED -> patchDeleted
			PatchLines.Kind.HUNK -> diffModified
			PatchLines.Kind.FILE -> hover
			PatchLines.Kind.OTHER -> null
		}

	fun of(kind: GitRefKind): Color =
		when (kind) {
			GitRefKind.HEAD -> head
			GitRefKind.LOCAL_BRANCH -> localBranch
			GitRefKind.REMOTE_BRANCH -> remoteBranch
			GitRefKind.TAG -> otherRef
		}
}

private val Dark =
	GitColors(
		isDark = true,
		background = Color(0xFF2B2D30),
		content = Color(0xFF1E1F22),
		foreground = Color(0xFFDFE1E5),
		secondary = Color(0xFF9DA0A8),
		disabled = Color(0xFF6F737A),
		separator = Color(0xFF393B40),
		border = Color(0xFF4E5157),
		hover = Color(0xFF393B40),
		selection = Color(0xFF2E436E),
		accent = Color(0xFF3574F0),
		link = Color(0xFF6B9BFA),
		error = Color(0xFFE37774),
		warning = Color(0xFFF2C55C),
		warningBackground = Color(0xFF3D3223),
		added = Color(0xFF73BD79),
		modified = Color(0xFF70AEFF),
		deleted = Color(0xFF868A91),
		untracked = Color(0xFFE88F89),
		conflict = Color(0xFFE37774),
		diffAdded = Color(0xFF294436),
		diffAddedStrong = Color(0xFF3B6B4F),
		diffModified = Color(0xFF2B3A4D),
		diffModifiedStrong = Color(0xFF385570),
		diffDeleted = Color(0xFF484A4A),
		patchDeleted = Color(0xFF4F2F33),
		lineNumber = Color(0xFF868A91),
		head = Color(0xFFF5D273),
		localBranch = Color(0xFF5FAD65),
		remoteBranch = Color(0xFFB589EC),
		otherRef = Color(0xFF868A91),
		currentBranchRow = Color(0xFF283044),
		graph =
			listOf(
				Color(0xFF548AF7),
				Color(0xFFE08855),
				Color(0xFF5FAD65),
				Color(0xFFA571E6),
				Color(0xFFD6AE58),
				Color(0xFF42B1A4),
				Color(0xFFDB5C5C),
				Color(0xFF99BBFF),
			),
	)

private val Light =
	GitColors(
		isDark = false,
		background = Color(0xFFF7F8FA),
		content = Color(0xFFFFFFFF),
		foreground = Color(0xFF000000),
		secondary = Color(0xFF6C707E),
		disabled = Color(0xFF818594),
		separator = Color(0xFFEBECF0),
		border = Color(0xFFC9CCD6),
		hover = Color(0xFFEBECF0),
		selection = Color(0xFFD4E2FF),
		accent = Color(0xFF3574F0),
		link = Color(0xFF315FBD),
		error = Color(0xFFCC3645),
		warning = Color(0xFFA46704),
		warningBackground = Color(0xFFFFF5DB),
		added = Color(0xFF067D17),
		modified = Color(0xFF0033B3),
		deleted = Color(0xFF6C707E),
		untracked = Color(0xFFB23247),
		conflict = Color(0xFFDE1B2E),
		diffAdded = Color(0xFFD6F0D8),
		diffAddedStrong = Color(0xFFA6DBAA),
		diffModified = Color(0xFFDFEBF9),
		diffModifiedStrong = Color(0xFFB4D0F2),
		diffDeleted = Color(0xFFDFE1E5),
		patchDeleted = Color(0xFFFFDCDD),
		lineNumber = Color(0xFF6C707E),
		head = Color(0xFFFFAF0F),
		localBranch = Color(0xFF369650),
		remoteBranch = Color(0xFF834DF0),
		otherRef = Color(0xFF6C707E),
		currentBranchRow = Color(0xFFEDF3FF),
		graph =
			listOf(
				Color(0xFF3574F0),
				Color(0xFFE56D17),
				Color(0xFF208A3C),
				Color(0xFF834DF0),
				Color(0xFFC27D04),
				Color(0xFF077A7F),
				Color(0xFFDB3B4B),
				Color(0xFF88ADF7),
			),
	)

fun gitColors(isDark: Boolean) = if (isDark) Dark else Light

private val LocalGitColors = staticCompositionLocalOf { Dark }

object GitTheme {
	val colors: GitColors
		@Composable @ReadOnlyComposable
		get() = LocalGitColors.current

	/** Text in another direction than that of the IDE stays at the side where text starts. */
	private val side: TextAlign
		@Composable @ReadOnlyComposable
		get() = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left

	val text: TextStyle
		@Composable @ReadOnlyComposable
		get() = TextStyle(color = colors.foreground, fontSize = 13.sp, lineHeight = 18.sp, textAlign = side, textDirection = TextDirection.Content)

	val small: TextStyle
		@Composable @ReadOnlyComposable
		get() = TextStyle(color = colors.secondary, fontSize = 12.sp, lineHeight = 16.sp, textAlign = side, textDirection = TextDirection.Content)

	val title: TextStyle
		@Composable @ReadOnlyComposable
		get() = text.copy(fontWeight = FontWeight.SemiBold)

	val code: TextStyle
		@Composable @ReadOnlyComposable
		get() =
			TextStyle(
				color = colors.foreground,
				fontSize = 12.sp,
				lineHeight = 17.sp,
				fontFamily = FontFamily.Monospace,
				textDirection = TextDirection.Ltr,
			)
}

/** Shows [content] in the colors of Android Studio, light or dark as the IDE is. */
@Composable
fun GitTheme(content: @Composable () -> Unit) {
	val colors = gitColors(isSystemInDarkTheme())
	val scheme = if (colors.isDark) darkColorScheme() else lightColorScheme()
	MaterialTheme(
		colorScheme =
			scheme.copy(
				primary = colors.accent,
				surface = colors.background,
				background = colors.background,
				onSurface = colors.foreground,
				onBackground = colors.foreground,
			),
	) {
		CompositionLocalProvider(
			LocalGitColors provides colors,
			LocalTextSelectionColors provides TextSelectionColors(colors.accent, colors.accent.copy(alpha = 0.35f)),
			content = content,
		)
	}
}

/** Shows code and its line numbers, which start at the left in every language. */
@Composable
fun LeftToRight(content: @Composable () -> Unit) {
	CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
