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
 * Which texts of a document the regular expressions of the queries are found in. The same names come again and
 * again in a file, and in each analysis of it. A document has its own, so its texts are not kept after it closes.
 */
class MatchResults {
	private val ofRegexes = ConcurrentHashMap<Regex, ConcurrentHashMap<String, Boolean>>()

	fun isFound(
		regex: Regex,
		text: String,
	): Boolean {
		if (text.length > MAX_LENGTH) return regex.containsMatchIn(text)
		val results = ofRegexes.getOrPut(regex) { ConcurrentHashMap() }
		results[text]?.let { return it }
		if (results.size >= MAX_RESULTS) results.clear()
		return regex.containsMatchIn(text).also { results[text] = it }
	}

	/** The text of a document that remembers its results. */
	interface Owner : CharSequence {
		val matchResults: MatchResults
	}

	companion object {
		private const val MAX_LENGTH = 64
		private const val MAX_RESULTS = 4096
		private val regexes = ConcurrentHashMap<String, Regex>()

		/**
		 * The regular expression of a query. It is the same one for the same [pattern].
		 *
		 * @throws java.util.regex.PatternSyntaxException if the [pattern] is not valid
		 */
		fun regexOf(pattern: String): Regex = regexes.getOrPut(pattern) { Regex(pattern) }

		/** Whether the [regex] is found in [captured], a part of the [document]. */
		fun isFound(
			regex: Regex,
			captured: String,
			document: CharSequence,
		): Boolean = (document as? Owner)?.matchResults?.isFound(regex, captured) ?: regex.containsMatchIn(captured)
	}
}
