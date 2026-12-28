package dev.mutwakil.androidide.shortcuts.groups

import android.view.KeyEvent
import dev.mutwakil.androidide.actions.etc.FindInFileAction
import dev.mutwakil.androidide.actions.etc.FindInProjectAction
import dev.mutwakil.androidide.actions.etc.ReplaceInProjectAction
import dev.mutwakil.androidide.commands.FindFilesCommand
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.shortcuts.Keybinding
import dev.mutwakil.androidide.shortcuts.ShortcutContext

internal class SearchAndReplaceGroup : ShortcutGroup {
	override fun shortcuts(): List<Keybinding> =
		listOf(
			defaultBinding(ctrlShift(KeyEvent.KEYCODE_F), FindInProjectAction.ID, ShortcutContext.EDITOR),
			defaultBinding(ctrl(KeyEvent.KEYCODE_F), FindInFileAction.ID, ShortcutContext.EDITOR),
			defaultBinding(ctrlShift(KeyEvent.KEYCODE_R), ReplaceInProjectAction.ID, ShortcutContext.EDITOR),
			editorCommandBinding(ctrlShift(KeyEvent.KEYCODE_N), FindFilesCommand.ID, emptyMap()),
		)
}
