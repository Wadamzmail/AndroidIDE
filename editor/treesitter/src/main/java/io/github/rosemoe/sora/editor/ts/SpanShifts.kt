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

import io.github.rosemoe.sora.lang.styling.Span

/*
 * Keep the colors of a line in place while it is edited, until it is analyzed again. The results keep what
 * the editor requires of the spans of a line: there is one at column 0, and the columns ascend.
 */

/** [spans] after text was inserted from [start] to [end]. */
internal fun spansAfterInsert(
	spans: List<Span>,
	start: Int,
	end: Int,
): MutableList<Span> =
	spans.mapTo(ArrayList(spans.size)) { span ->
		if (span.column > 0 && span.column >= start) span.movedTo(span.column + end - start) else span
	}

/** [spans] after the text from [start] to [end] was deleted. */
internal fun spansAfterDelete(
	spans: List<Span>,
	start: Int,
	end: Int,
): MutableList<Span> {
	val result = ArrayList<Span>(spans.size)
	spans.filterTo(result) { it.column < start }
	// Of the spans that began in the deleted text, the last one covers what follows it.
	spans.lastOrNull { it.column in start..end }?.let { result += it.movedTo(start) }
	spans.filter { it.column > end }.mapTo(result) { it.movedTo(it.column - (end - start)) }
	return result
}

/** A copy, because the editor may be drawing from the same span. */
private fun Span.movedTo(column: Int): Span = copy().also { it.column = column }
