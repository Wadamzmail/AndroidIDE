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

import io.github.rosemoe.sora.editor.ts.predicate.builtin.MatchResults

/**
 * The text of one analysis, which never changes, with the places of its lines. The analysis takes many short
 * parts of the text, which is far cheaper from a string than from the editor's own text.
 */
internal class TextLines(
	private val text: String,
	override val matchResults: MatchResults = MatchResults(),
) : CharSequence by text,
	MatchResults.Owner {
	/** Where each line starts. A line ends with `\n`, `\r\n` or `\r`, as in the editor. */
	private val starts: IntArray

	init {
		var starts = IntArray(text.length / 32 + 16)
		var count = 1
		var index = 0
		while (index < text.length) {
			val char = text[index++]
			if (char != '\n' && char != '\r') continue
			if (char == '\r' && index < text.length && text[index] == '\n') index++
			if (count == starts.size) starts = starts.copyOf(count * 2)
			starts[count++] = index
		}
		this.starts = starts.copyOf(count)
	}

	val lineCount: Int
		get() = starts.size

	fun startOf(line: Int): Int = starts[line]

	/** The end of the [line], before what separates it from the next one. */
	fun endOf(line: Int): Int {
		if (line == starts.lastIndex) return text.length
		val next = starts[line + 1]
		return if (next - 2 >= starts[line] && text[next - 1] == '\n' && text[next - 2] == '\r') next - 2 else next - 1
	}

	fun substring(
		start: Int,
		end: Int,
	): String = text.substring(start, end)

	override fun toString() = text
}
