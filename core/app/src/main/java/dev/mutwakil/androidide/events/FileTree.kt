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

package dev.mutwakil.androidide.events

import dev.mutwakil.androidide.eventbus.events.Event
import dev.mutwakil.androidide.models.SheetOption
import java.io.File

internal data class FileContextMenuItemClickEvent(val option: SheetOption) : Event()

/** Asks the file tree to read its files again, and to show [file] if its view has it. */
data class RevealInFileTreeEvent(val file: File) : Event()

class ListProjectFilesRequestEvent : Event()
