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
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.utils

import java.io.File
import java.nio.file.Files

/** Returns a stable path for identifying the same project across app entry points. */
internal fun File.canonicalProjectLocation(): String = runCatching { canonicalPath }.getOrElse { absolutePath }

/**
 * Whether this path itself is a link. A project is listed by the directory it is in, so its place has
 * been taken by a link to something that the user did not choose.
 */
internal fun File.isReplacedByLink(): Boolean = Files.isSymbolicLink(toPath())

internal fun File.isDeletedProjectDirectory(): Boolean {
    val parent = parentFile ?: return false
    return !exists() && parent.isDirectory && parent.canRead()
}