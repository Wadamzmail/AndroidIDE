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
 */

package dev.mutwakil.androidide.actions.etc

import android.content.Context
import androidx.core.content.ContextCompat
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.EditorRelatedAction
import dev.mutwakil.androidide.resources.R

/** @author Akash Yadav */
class FindInFileAction() : EditorRelatedAction() {

  override val id: String = ID
  override var requiresUIThread: Boolean = true

  override var order: Int = 0

  companion object {
    const val ID = "ide.editor.find.inFile"
  }

  constructor(context: Context, order: Int) : this() {
    this.label = context.getString(R.string.menu_find_file)
    this.icon = ContextCompat.getDrawable(context, R.drawable.ic_search_file)
    this.order = order
  }

  override suspend fun execAction(data: ActionData): Boolean {
    val editor = data.getEditorView() ?: return false
    editor.beginSearch()
    return true
  }
}
