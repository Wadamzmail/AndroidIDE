package dev.mutwakil.androidide.shortcuts.groups

import android.view.KeyEvent
import dev.mutwakil.androidide.actions.editor.QuickDocumentationAction
import dev.mutwakil.androidide.shortcuts.Keybinding
import dev.mutwakil.androidide.shortcuts.ShortcutContext

/** Shortcuts that tell about the code at the caret. */
internal class CodeInsightGroup : ShortcutGroup {
	override fun shortcuts(): List<Keybinding> =
		listOf(
			defaultBinding(ctrl(KeyEvent.KEYCODE_Q), QuickDocumentationAction.ID, ShortcutContext.EDITOR),
		)
}
