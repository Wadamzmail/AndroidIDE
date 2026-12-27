package dev.mutwakil.androidide.plugins.services

import dev.mutwakil.androidide.plugins.templates.AitTemplateBuilder
import java.io.File

interface IdeTemplateService {
	fun createTemplateBuilder(name: String): AitTemplateBuilder

	/**
	 * Copies [aitFile] into the IDE's templates folder, so it is offered for new projects. Needs
	 * `filesystem.write`. A copy that already holds the same bytes is left untouched and no change
	 * is reported, so registering the same templates in every `activate()` costs only reading both
	 * files.
	 * Returns false if the permission is missing, [aitFile] is missing or not a `.ait`, or the copy
	 * fails.
	 */
	fun registerTemplate(aitFile: File): Boolean

	fun unregisterTemplate(templateFileName: String): Boolean

	fun isTemplateRegistered(templateFileName: String): Boolean

	fun getRegisteredTemplates(): List<String>

	fun reloadTemplates()
}
