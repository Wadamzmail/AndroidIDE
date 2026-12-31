/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 *******************************************************************************
 *    sora-editor - the awesome code editor for Android
 *    https://github.com/Rosemoe/sora-editor
 *    Copyright (C) 2020-2023  Rosemoe
 *
 *     This library is free software; you can redistribute it and/or
 *     modify it under the terms of the GNU Lesser General Public
 *     License as published by the Free Software Foundation; either
 *     version 2.1 of the License, or (at your option) any later version.
 *
 *     This library is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *     Lesser General Public License for more details.
 *
 *     You should have received a copy of the GNU Lesser General Public
 *     License along with this library; if not, write to the Free Software
 *     Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301
 *     USA
 *
 *     Please contact Rosemoe by email 2073412493@qq.com if you need
 *     additional information or have any questions
 ******************************************************************************/

package io.github.rosemoe.sora.editor.ts

import android.util.LruCache
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.text.CharPosition

/**
 * The spans that the lines were last drawn with. Every edit makes a new [LineSpansGenerator], and they share
 * this, so that a line keeps its colors until the new one has analyzed it. Without that, all the visible
 * lines would lose their colors for a moment after each edit.
 */
internal class LineSpansCache(
	maxLines: Int = MAX_LINES,
) {
	/** @property isCurrent Whether the current [owner] made the [spans]. */
	class Entry(
		val spans: MutableList<Span>,
		val isCurrent: Boolean,
	)

	private class Line(
		val spans: MutableList<Span>,
		val generation: Int,
	)

	private val lines = LruCache<Int, Line>(maxLines)
	private var owner: Any? = null

	/** Which owner this is. The lines keep this and not the owner, which has the whole text of the file. */
	private var generation = 0

	/** The lines whose spans changed since they were drawn. */
	private val changedLines = mutableSetOf<Int>()

	/** Whether the lines moved with an edit that the analyzer has not been told of yet. */
	private var isEditing = false

	/**
	 * From now on only [newOwner] can add lines. Those of the owner before it stay, but are not current. In
	 * the middle of an edit, it cannot add any either, as it knows only the text before that.
	 */
	@Synchronized
	fun takeOver(newOwner: Any) {
		owner = newOwner.takeUnless { isEditing }
		generation++
	}

	/** No spans that are made by now know the text after the edit, whoever makes them. */
	private fun startEdit() {
		isEditing = true
		owner = null
	}

	/** The analyzer was told of the edit that the lines moved with. */
	@Synchronized
	fun finishEdit() {
		isEditing = false
	}

	/** The text is not the one that [oldOwner] knows any more, so its spans would have the wrong places. */
	@Synchronized
	fun release(oldOwner: Any) {
		if (oldOwner === owner) owner = null
	}

	@Synchronized
	operator fun get(line: Int): Entry? = lines.get(line)?.let { Entry(it.spans, it.generation == generation) }

	/** Returns whether the spans were added, which those of a former owner are not. */
	@Synchronized
	fun put(
		line: Int,
		spans: MutableList<Span>,
		by: Any,
	): Boolean {
		if (by !== owner) return false
		// After an edit most lines get the spans that they had
		if (lines.put(line, Line(spans, generation))?.spans != spans) changedLines.add(line)
		return true
	}

	@get:Synchronized
	val hasChangedLines: Boolean
		get() = changedLines.isNotEmpty()

	/** The changed lines, which count as drawn from now on. */
	@Synchronized
	fun takeChangedLines(): ChangedLines = ChangedLines(changedLines.toSet()).also { changedLines.clear() }

	@Synchronized
	fun adjustOnInsert(
		start: CharPosition,
		end: CharPosition,
	) {
		startEdit()
		val lineDiff = end.line - start.line
		if (lineDiff == 0) {
			replace(start.line) { spansAfterInsert(it, start.column, end.column) }
			return
		}
		rebuild { line, value ->
			if (line <= start.line) lines.put(line, value)
			if (line == start.line) lines.put(line + lineDiff, Line(value.spans.mapTo(ArrayList()) { it.copy() }, value.generation))
			if (line > start.line) lines.put(line + lineDiff, value)
		}
	}

	@Synchronized
	fun adjustOnDelete(
		start: CharPosition,
		end: CharPosition,
	) {
		startEdit()
		val lineDiff = end.line - start.line
		if (lineDiff == 0) {
			replace(start.line) { spansAfterDelete(it, start.column, end.column) }
			return
		}
		rebuild { line, value ->
			if (line <= start.line) lines.put(line, value)
			if (line > end.line) lines.put(line - lineDiff, value)
		}
	}

	private inline fun replace(
		line: Int,
		change: (List<Span>) -> MutableList<Span>,
	) {
		lines.get(line)?.let { lines.put(line, Line(change(it.spans), it.generation)) }
	}

	private inline fun rebuild(action: (line: Int, value: Line) -> Unit) {
		val snapshot = lines.snapshot()
		lines.evictAll()
		for ((line, value) in snapshot) action(line, value)
		// Which of the lines these are now is not worth finding out
		if (changedLines.isNotEmpty()) changedLines.addAll(lines.snapshot().keys)
	}

	companion object {
		/** More than fit on a screen at the smallest text size. */
		const val MAX_LINES = 300
	}
}
