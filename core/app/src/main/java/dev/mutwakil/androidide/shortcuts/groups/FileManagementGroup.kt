package dev.mutwakil.androidide.shortcuts.groups

import android.view.KeyEvent
import dev.mutwakil.androidide.actions.file.CloseFileAction
import dev.mutwakil.androidide.actions.file.SaveFileAction
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.shortcuts.Keybinding
import dev.mutwakil.androidide.shortcuts.ShortcutContext

internal class FileManagementGroup : ShortcutGroup {
	override fun shortcuts(): List<Keybinding> =
		listOf(
			defaultBinding(ctrl(KeyEvent.KEYCODE_S), SaveFileAction.ID, ShortcutContext.EDITOR),
			defaultBinding(ctrl(KeyEvent.KEYCODE_F4), CloseFileAction.ID, ShortcutContext.EDITOR),
		)
}
