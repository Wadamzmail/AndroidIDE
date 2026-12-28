package dev.mutwakil.androidide.shortcuts

import dev.mutwakil.androidide.shortcuts.groups.CodeInsightGroup
import dev.mutwakil.androidide.shortcuts.groups.FileManagementGroup
import dev.mutwakil.androidide.shortcuts.groups.ProjectsAndSolutionsGroup
import dev.mutwakil.androidide.shortcuts.groups.SearchAndReplaceGroup
import dev.mutwakil.androidide.shortcuts.groups.ShortcutGroup
import dev.mutwakil.androidide.shortcuts.groups.WindowsAndDisplayGroup

/**
 * Provides the set of available shortcut groups for the IDE.
 */
class ShortcutGroupProvider {
	/** Returns every built-in group, in the order their bindings enter the default keymap. */
	fun all(): List<ShortcutGroup> =
		listOf(
			ProjectsAndSolutionsGroup(),
			WindowsAndDisplayGroup(),
			FileManagementGroup(),
			SearchAndReplaceGroup(),
			CodeInsightGroup(),
		)
}
