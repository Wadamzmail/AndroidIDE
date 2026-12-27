package dev.mutwakil.androidide.layouteditor.editor.callers.containers

import android.content.Context
import android.view.View
import dev.mutwakil.androidide.layouteditor.editor.palette.containers.TabItemDesign
import dev.mutwakil.androidide.layouteditor.managers.ProjectManager
import dev.mutwakil.androidide.layouteditor.managers.ValuesManager
import dev.mutwakil.androidide.layouteditor.tools.ValuesResourceParser

object TabItemCaller {
	@JvmStatic
	fun setText(
		target: View,
		value: String,
		context: Context,
	) {
		val project = if (value.startsWith("@string/")) ProjectManager.instance.openedProject else null
		val text = project?.let { ValuesManager.getValueFromResources(ValuesResourceParser.TAG_STRING, value, it.stringsPath) }
		(target as TabItemDesign).tab?.text = text ?: value
	}
}
