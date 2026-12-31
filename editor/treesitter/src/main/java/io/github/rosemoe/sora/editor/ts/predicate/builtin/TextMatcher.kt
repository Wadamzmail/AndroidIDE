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

package io.github.rosemoe.sora.editor.ts.predicate.builtin

import java.util.concurrent.ConcurrentHashMap

/**
 * Tells whether a regular expression is found in a text, and remembers it. The same names come again and
 * again in a file, and in each analysis of it.
 */
class TextMatcher(
	pattern: String,
) {
	private val regex = Regex(pattern)
	private val results = ConcurrentHashMap<String, Boolean>()

	fun matches(text: String): Boolean {
		if (text.length > MAX_LENGTH) return regex.containsMatchIn(text)
		results[text]?.let { return it }
		if (results.size >= MAX_RESULTS) results.clear()
		return regex.containsMatchIn(text).also { results[text] = it }
	}

	companion object {
		private const val MAX_LENGTH = 64
		private const val MAX_RESULTS = 4096
		private val matchers = ConcurrentHashMap<String, TextMatcher>()

		/** @throws java.util.regex.PatternSyntaxException if the [pattern] is not valid */
		fun of(pattern: String): TextMatcher = matchers[pattern] ?: TextMatcher(pattern).also { matchers[pattern] = it }
	}
}
