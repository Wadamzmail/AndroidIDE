package dev.mutwakil.androidide.shortcuts.groups

import android.view.KeyEvent
import dev.mutwakil.androidide.actions.sidebar.FileTreeSidebarAction
import dev.mutwakil.androidide.actions.sidebar.PreferencesSidebarAction
import dev.mutwakil.androidide.actions.sidebar.TerminalSidebarAction
import dev.mutwakil.androidide.commands.DismissCommand
import dev.mutwakil.androidide.commands.MainScreenCommand
import dev.mutwakil.androidide.commands.OpenKeymapFileCommand
import dev.mutwakil.androidide.commands.ShowBottomPanelCommand
import dev.mutwakil.androidide.commands.ShowSidebarCommand
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.shortcuts.Keybinding
import dev.mutwakil.androidide.shortcuts.ShortcutContext

internal class WindowsAndDisplayGroup : ShortcutGroup {
	override fun shortcuts(): List<Keybinding> =
		listOf(
			defaultBinding(alt(KeyEvent.KEYCODE_F12), TerminalSidebarAction.ID, ShortcutContext.EDITOR),
			defaultBinding(alt(KeyEvent.KEYCODE_F12), MainScreenCommand.Destination.TERMINAL.commandId, ShortcutContext.MAIN),
			defaultBinding(ctrlAlt(KeyEvent.KEYCODE_S), PreferencesSidebarAction.ID, ShortcutContext.EDITOR),
			defaultBinding(ctrlAlt(KeyEvent.KEYCODE_S), MainScreenCommand.Destination.PREFERENCES.commandId, ShortcutContext.MAIN),
			editorCommandBinding(
				alt(KeyEvent.KEYCODE_1),
				ShowSidebarCommand.ID,
				mapOf(ShowSidebarCommand.PARAM_DESTINATION to FileTreeSidebarAction.ID),
			),
			editorCommandBinding(
				// Android Studio binds no key to its Build window; Alt+4 is its Run window, where build output shows.
				alt(KeyEvent.KEYCODE_4),
				ShowBottomPanelCommand.ID,
				mapOf(ShowBottomPanelCommand.PARAM_TAB to "buildOutput"),
			),
			editorCommandBinding(unmodified(KeyEvent.KEYCODE_ESCAPE), DismissCommand.ID, emptyMap()),
			editorCommandBinding(ctrlShift(KeyEvent.KEYCODE_COMMA), OpenKeymapFileCommand.ID, emptyMap()),
		)
}
