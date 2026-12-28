package dev.mutwakil.androidide.actions.editor

import android.content.Context
import androidx.core.content.ContextCompat
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.EditorRelatedAction
import dev.mutwakil.androidide.lsp.xml.XMLLanguageServer
import dev.mutwakil.androidide.resources.R

/** Shows the signature and the documentation of the name at the cursor. */
class QuickDocumentationAction(
	context: Context,
	override val order: Int,
) : EditorRelatedAction() {
	override val id: String = ID
	override var location: ActionItem.Location = ActionItem.Location.EDITOR_TEXT_ACTIONS

	init {
		label = context.getString(R.string.action_quick_documentation)
		icon = ContextCompat.getDrawable(context, R.drawable.ic_docs)
	}

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (!visible) return
		// The XML server documents nothing yet.
		visible = data.getEditor()?.run { languageServer != null && languageServer !is XMLLanguageServer } == true
		enabled = visible
	}

	override suspend fun execAction(data: ActionData): Any {
		data.getEditor()?.quickDocumentation() ?: return false
		return true
	}

	companion object {
		const val ID = "ide.editor.code.actions.quickDocumentation"
	}
}
