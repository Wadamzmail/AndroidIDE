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

package dev.mutwakil.androidide.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.mutwakil.androidide.filetree.FileTree
import dev.mutwakil.androidide.filetree.FileTreeLabels
import dev.mutwakil.androidide.filetree.FileTreeNode
import dev.mutwakil.androidide.filetree.FileTreeRows
import dev.mutwakil.androidide.filetree.FileTreeView
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * Keeps the file tree of the open project while the sidebar shows something else.
 *
 * @author Akash Yadav
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FileTreeViewModel(
	application: Application,
) : AndroidViewModel(application) {
	private val tree = MutableStateFlow<FileTree?>(null)

	val rows: StateFlow<FileTreeRows?> =
		tree.filterNotNull().flatMapLatest { it.rows }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

	val view: StateFlow<FileTreeView> =
		tree.filterNotNull().flatMapLatest { it.view }.stateIn(viewModelScope, SharingStarted.Eagerly, GeneralPreferences.fileTreeView.toView())

	/** What is being read because the user asked for it. See [FileTree.loading]. */
	val loading: Flow<Set<String>> = tree.filterNotNull().flatMapLatest { it.loading }

	private val _revealed = MutableStateFlow<String?>(null)

	/** The id of a node to go to, until [takeRevealed] is called with it. */
	val revealed: StateFlow<String?> = _revealed.asStateFlow()

	private val _notShown = Channel<Unit>(Channel.CONFLATED)

	/** Tells that the user asked for a file that the current view does not have. */
	val notShown = _notShown.receiveAsFlow()

	/** Shows the files of [project], or reads them again if it is shown already. */
	fun open(project: File) {
		val current = tree.value
		if (current?.project == project) {
			change { refresh() }
			return
		}
		_revealed.value = null
		tree.value = FileTree(project, GeneralPreferences.fileTreeView.toView(), FileTreeLabels(getApplication<Application>()))
		change { refresh() }
	}

	fun show(view: FileTreeView) {
		GeneralPreferences.fileTreeView = view.name
		change { show(view) }
	}

	fun toggle(node: FileTreeNode) = change { toggle(node) }

	fun collapseAll() = change { collapseAll() }

	fun reveal(
		file: File,
		tellIfNotShown: Boolean = false,
	) = change {
		val id = reveal(file)
		if (this !== tree.value) return@change
		if (id != null) _revealed.value = id else if (tellIfNotShown) _notShown.send(Unit)
	}

	/** Whether the view has to go to the node with [id] now. It is only true once. */
	fun takeRevealed(id: String): Boolean = _revealed.compareAndSet(id, null)

	private fun change(action: suspend FileTree.() -> Unit) {
		val tree = tree.value ?: return
		viewModelScope.launch { tree.action() }
	}

	private fun String?.toView() = FileTreeView.entries.firstOrNull { it.name == this } ?: FileTreeView.ANDROID
}
