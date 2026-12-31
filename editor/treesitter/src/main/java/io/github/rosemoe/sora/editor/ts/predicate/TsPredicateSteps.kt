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

package io.github.rosemoe.sora.editor.ts.predicate

/** The [steps] of one predicate. They are the same for every match, so what a predicate makes of them is kept. */
class TsPredicateSteps(
	steps: List<TsClientPredicateStep>,
) : List<TsClientPredicateStep> by steps {
	@Volatile
	private var prepared: Any? = null

	/** What [prepare] made of the steps the first time. */
	@Suppress("UNCHECKED_CAST")
	fun <T : Any> prepared(prepare: (List<TsClientPredicateStep>) -> T): T = (prepared ?: prepare(this).also { prepared = it }) as T
}

/** As [TsPredicateSteps.prepared], but steps of another class have nowhere to keep it. */
fun <T : Any> List<TsClientPredicateStep>.prepared(prepare: (List<TsClientPredicateStep>) -> T): T =
	(this as? TsPredicateSteps)?.prepared(prepare) ?: prepare(this)
