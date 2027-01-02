package dev.mutwakil.androidide.git

import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.editor.ui.IDEEditor
import dev.mutwakil.androidide.editor.ui.LineMark
import dev.mutwakil.androidide.git.core.ConflictFile
import dev.mutwakil.androidide.git.core.PatchLines
import dev.mutwakil.androidide.git.ui.GitColors
import dev.mutwakil.androidide.git.ui.gitColors
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.SideIconClickEvent
import io.github.rosemoe.sora.lang.styling.color.ResolvableColor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import java.io.File

/** Shows the conflicts in the text of [editor], or the lines of a patch, in colors. */
class EditorGitMarks(
	private val editor: IDEEditor,
	file: File,
) {
	data class Conflict(
		val place: ConflictFile.Place,
		val oursLabel: String,
		val theirsLabel: String,
	)

	private var isPatch = isPatch(file)
	private val delayed = Runnable { update() }
	private var isAccepting = false

	var conflicts by mutableStateOf(emptyList<Conflict>())
		private set

	/** The index of the conflict that the cursor is in, or that is before it. */
	var current by mutableIntStateOf(0)
		private set

	/** Called when [conflicts] changed. */
	var onChange: () -> Unit = {}

	init {
		editor.subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
			if (isAccepting) return@subscribeEvent
			editor.removeCallbacks(delayed)
			if (editor.text.lineCount <= LARGE) update() else editor.postDelayed(delayed, DELAY)
		}
		editor.subscribeEvent(SelectionChangeEvent::class.java) { _, _ -> updateCurrent() }
		editor.subscribeEvent(SideIconClickEvent::class.java) { event, _ ->
			val line = event.clickedIcon.line
			val conflict = conflicts.firstOrNull { line == it.place.start || line == it.place.end } ?: return@subscribeEvent
			event.intercept()
			accept(conflict, ours = line == conflict.place.start, theirs = line == conflict.place.end)
		}
	}

	fun setFile(file: File) {
		isPatch = isPatch(file)
		update()
	}

	private fun isPatch(file: File) = file.extension.lowercase() in setOf("patch", "diff")

	private fun update() {
		if (editor.isReleased) return
		val before = conflicts
		conflicts = if (isPatch) emptyList() else findConflicts()
		updateCurrent()
		val marks = if (isPatch) marksOfPatch() else marksOfConflicts()
		if (marks.isNotEmpty() || editor.lineMarks.isNotEmpty()) editor.lineMarks = marks
		if (conflicts != before) onChange()
	}

	private fun updateCurrent() {
		val line = editor.cursor.leftLine
		current = conflicts.indexOfLast { it.place.start <= line }.coerceAtLeast(0)
	}

	private fun lines() = List(editor.text.lineCount) { editor.text.getLineString(it) }

	private fun findConflicts(): List<Conflict> {
		val text = editor.text
		// Nearly every file has none, and this runs with each letter that is typed
		if ((0 until text.lineCount).none { text.getColumnCount(it) >= MARKER.length && text.getLine(it).startsWith(MARKER) }) return emptyList()
		val lines = lines()
		return ConflictFile.find(lines).map {
			Conflict(it, ConflictFile.labelOf(lines[it.start]).ifEmpty { "ours" }, ConflictFile.labelOf(lines[it.end]).ifEmpty { "theirs" })
		}
	}

	private fun marksOfConflicts(): Map<Int, LineMark> {
		if (conflicts.isEmpty()) return emptyMap()
		val ours = LineMark(color { it.diffAdded })
		val theirs = LineMark(color { it.diffModified })
		val common = LineMark(color { it.diffDeleted })
		val oursMarker = LineMark(color { it.diffAddedStrong }, acceptIcon())
		val theirsMarker = LineMark(color { it.diffModifiedStrong }, acceptIcon())
		return buildMap {
			for ((place) in conflicts) {
				for (line in place.start..place.end) {
					this[line] =
						when {
							line == place.start -> oursMarker
							line == place.end -> theirsMarker
							line < place.base -> ours
							line > place.separator -> theirs
							else -> common
						}
				}
			}
		}
	}

	private fun marksOfPatch(): Map<Int, LineMark> {
		val marks = PatchLines.Kind.entries.associateWith { kind -> LineMark(color { it.of(kind) ?: Color.Transparent }) }
		return buildMap {
			PatchLines.kindsOf(lines()).forEachIndexed { line, kind ->
				if (kind != PatchLines.Kind.OTHER) this[line] = marks.getValue(kind)
			}
		}
	}

	private fun acceptIcon() =
		AppCompatResources.getDrawable(editor.context, R.drawable.ic_git_accept)?.mutate()?.apply {
			setTint(editor.colorScheme.gitColors().foreground.toArgb())
		}

	/** The color schemes of the editor can be dark in a light IDE. */
	private fun EditorColorScheme.gitColors() = gitColors(ColorUtils.calculateLuminance(getColor(EditorColorScheme.WHOLE_BACKGROUND)) < 0.5)

	private fun color(of: (GitColors) -> Color) = ResolvableColor { scheme -> of(scheme.gitColors()).toArgb() }

	fun goToNext() = goTo(conflicts.firstOrNull { it.place.start > editor.cursor.leftLine } ?: conflicts.firstOrNull())

	fun goToPrevious() = goTo(conflicts.lastOrNull { it.place.start < editor.cursor.leftLine } ?: conflicts.lastOrNull())

	private fun goTo(conflict: Conflict?) {
		if (conflict != null) editor.setSelection(conflict.place.start, 0)
	}

	/** Leaves only the lines of the chosen sides of [conflict], as one step to undo. */
	fun accept(
		conflict: Conflict,
		ours: Boolean,
		theirs: Boolean,
	) {
		// What is shown can be older than the text
		update()
		if (!editor.isEditable || conflict !in conflicts) return
		val place = conflict.place
		val text = editor.text
		isAccepting = true
		text.beginBatchEdit()
		try {
			// From the last line to the first, as the numbers of those after a deleted line change
			deleteLines(if (theirs) place.end else place.separator, place.end)
			if (theirs) deleteLines(if (ours) place.base else place.start, place.separator)
			if (ours) {
				if (!theirs) deleteLines(place.base, place.separator - 1)
				deleteLines(place.start, place.start)
			}
		} finally {
			text.endBatchEdit()
			isAccepting = false
		}
		update()
		goTo(conflicts.getOrNull(current))
	}

	private fun deleteLines(
		first: Int,
		last: Int,
	) {
		if (first > last) return
		val text = editor.text
		when {
			last + 1 < text.lineCount -> text.delete(first, 0, last + 1, 0)
			first > 0 -> text.delete(first - 1, text.getColumnCount(first - 1), last, text.getColumnCount(last))
			else -> text.delete(0, 0, last, text.getColumnCount(last))
		}
	}

	private companion object {
		const val MARKER = "<<<<<<<"

		/** With more lines than this, the marks follow when the user stops typing. */
		const val LARGE = 5000
		const val DELAY = 300L
	}
}
