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

import dev.mutwakil.androidide.roomData.recentproject.RecentProject
import dev.mutwakil.androidide.templates.Language
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Collapses Recents rows that resolve to the same directory, keeping useful project metadata. */
internal fun reconcileRecentProjectLocations(projects: List<RecentProject>): List<RecentProject> =
    projects
        .groupBy { project -> File(project.location).canonicalProjectLocation() }
        .toList()
        .mergeSameDirectories()
        .map { merged ->
            // The newest known values are taken.
            val duplicates = merged.sortedByDescending { it.lastModified.toLongOrNull() ?: 0 }
            val latest = duplicates.maxBy { it.id }
            val earliestCreatedAt =
                duplicates
                    .mapNotNull { project ->
                        project.createdAt.toLongOrNull()?.let { it to project.createdAt }
                    }.minByOrNull { it.first }
                    ?.second ?: latest.createdAt
            val latestModifiedAt =
                duplicates
                    .mapNotNull { project ->
                        project.lastModified.toLongOrNull()?.let { it to project.lastModified }
                    }.maxByOrNull { it.first }
                    ?.second ?: latest.lastModified
            latest.copy(
                location = File(latest.location).canonicalProjectLocation(),
                createdAt = earliestCreatedAt,
                lastModified = latestModifiedAt,
                templateName = duplicates.firstUsefulValue { it.templateName },
                language = duplicates.firstUsefulValue { it.language },
            )
        }

/**
 * Two canonical paths can still be the same directory: shared storage ignores case, and Android mounts
 * it in several places.
 */
private fun List<Pair<String, List<RecentProject>>>.mergeSameDirectories(): List<List<RecentProject>> =
    groupBy { (location, _) -> File(location).name.lowercase() }.values.flatMap { variants ->
        val directories = mutableListOf<Pair<String, MutableList<RecentProject>>>()
        for ((location, projects) in variants) {
            val same = directories.firstOrNull { isSameDirectory(it.first, location) }
            if (same == null) directories += location to projects.toMutableList() else same.second += projects
        }
        directories.map { it.second }
    }

internal fun isSameDirectory(
    first: String,
    second: String,
): Boolean =
    try {
        Files.isSameFile(File(first).toPath(), File(second).toPath())
    } catch (e: IOException) {
        false
    }

private inline fun <T> List<RecentProject>.firstUsefulValue(value: (RecentProject) -> T): T {
    val unknown = Language.Unknown.lang
    return firstNotNullOfOrNull { project ->
        value(project).takeUnless { it.toString().equals(unknown, ignoreCase = true) }
    } ?: value(first())
}