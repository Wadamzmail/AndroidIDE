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
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.actions.etc

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.MenuItem
import androidx.core.content.ContextCompat
import com.android.aaptcompiler.AaptResourceType.LAYOUT
import com.android.aaptcompiler.extractPathData
import com.blankj.utilcode.util.KeyboardUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.EditorRelatedAction
import dev.mutwakil.androidide.actions.markInvisible
import dev.mutwakil.androidide.activities.editor.EditorHandlerActivity
import dev.mutwakil.androidide.editor.ui.IDEEditor
import dev.mutwakil.androidide.layouteditor.activities.EditorActivity
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import dev.mutwakil.androidide.layouteditor.tools.ValidationResult
import dev.mutwakil.androidide.layouteditor.tools.XmlLayoutParser
import dev.mutwakil.androidide.layouteditor.utils.Constants
import dev.mutwakil.androidide.resources.R
import org.slf4j.LoggerFactory
import java.io.File

/** @author Akash Yadav */
class PreviewLayoutAction(
	context: Context,
	override val order: Int,
) : EditorRelatedAction() {
	override val id: String = "ide.editor.previewLayout"

	override var requiresUIThread: Boolean = false

	init {
		label = context.getString(R.string.title_preview_layout)
		icon = ContextCompat.getDrawable(context, R.drawable.ic_preview_layout)
	}

	override fun prepare(data: ActionData) {
		super.prepare(data)

		if (data.getActivity() == null) {
			markInvisible()
			return
		}

		val file = data.getEditor()?.file
		if (file == null || data.requireActivity().editorViewModel.isInitializing || !isLayoutFile(file)) {
			markInvisible()
			return
		}

		visible = true
		enabled = true
	}

	private fun isLayoutFile(file: File): Boolean =
		file.name.endsWith(".xml") &&
			try {
				extractPathData(file).type == LAYOUT
			} catch (err: Throwable) {
				false
			}

	override fun getShowAsActionFlags(data: ActionData): Int {
		val activity = data.getActivity() ?: return super.getShowAsActionFlags(data)
		return if (KeyboardUtils.isSoftInputVisible(activity)) {
			MenuItem.SHOW_AS_ACTION_IF_ROOM
		} else {
			MenuItem.SHOW_AS_ACTION_ALWAYS
		}
	}

	override suspend fun execAction(data: ActionData): Boolean {
		val activity = data.requireActivity()
		activity.saveAll()
		return true
	}

	override fun postExec(
		data: ActionData,
		result: Any,
	) {
		val activity = data.requireActivity()
		val editor = data.getEditor() ?: return
		val file = editor.file?.takeIf(::isLayoutFile) ?: return
		val sourceCode = editor.text.toString()

		try {
			val converted = ConvertImportedXml(sourceCode).getXmlConverted(activity)
			if (converted == null) {
				showXmlValidationError(
					activity,
					activity.getString(R.string.xml_validation_error_invalid_file),
				)
				return
			}

			val validator = XmlLayoutParser(activity)

			val result = validator.validateXml(converted, activity)
			when (result) {
				is ValidationResult.Success -> activity.previewXmlLayout(file)
				is ValidationResult.Error -> showXmlValidationError(activity, result.formattedMessage)
			}
		} catch (e: Exception) {
			showXmlValidationError(
				activity,
				activity.getString(R.string.xml_error_generic, e.message ?: ""),
			)
		}
	}

	private fun EditorHandlerActivity.previewXmlLayout(file: File) {
		val layoutDir = file.absoluteFile.parentFile ?: return
		val intent = Intent(this, EditorActivity::class.java)
		intent.putExtra(Constants.EXTRA_KEY_FILE_PATH, layoutDir.parent)
		intent.putExtra(Constants.EXTRA_KEY_LAYOUT_DIR_NAME, layoutDir.name)
		intent.putExtra(Constants.EXTRA_KEY_LAYOUT_FILE_NAME, file.name.substringBefore("."))
		uiDesignerResultLauncher?.launch(intent)
	}

	private fun ActionData.requireEditor(): IDEEditor =
		this.getEditor()
			?: throw IllegalArgumentException("An editor instance is required but none was provided")

	private fun showXmlValidationError(
		activity: Context,
		message: String?,
	) {
		val safeMessage =
			message?.takeIf { it.isNotBlank() }
				?: activity.getString(R.string.xml_validation_error_generic)
		(activity as? EditorHandlerActivity)?.runOnUiThread {
			MaterialAlertDialogBuilder(activity)
				.setTitle(R.string.xml_validation_error_title)
				.setMessage(safeMessage)
				.setPositiveButton(android.R.string.ok, null)
				.show()
		}
	}
}
