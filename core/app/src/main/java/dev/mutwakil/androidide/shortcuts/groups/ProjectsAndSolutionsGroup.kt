package dev.mutwakil.androidide.shortcuts.groups

import android.view.KeyEvent
import dev.mutwakil.androidide.commands.MainScreenCommand
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.shortcuts.Keybinding
import dev.mutwakil.androidide.shortcuts.ShortcutContext

internal class ProjectsAndSolutionsGroup : ShortcutGroup {
	override fun shortcuts(): List<Keybinding> =
		listOf(
			defaultBinding(ctrl(KeyEvent.KEYCODE_N), MainScreenCommand.Destination.CREATE_PROJECT.commandId, ShortcutContext.MAIN),
			defaultBinding(ctrl(KeyEvent.KEYCODE_O), MainScreenCommand.Destination.OPEN_PROJECT.commandId, ShortcutContext.MAIN),
			defaultBinding(ctrlShift(KeyEvent.KEYCODE_O), MainScreenCommand.Destination.CLONE_REPOSITORY.commandId, ShortcutContext.MAIN),
		)
}
