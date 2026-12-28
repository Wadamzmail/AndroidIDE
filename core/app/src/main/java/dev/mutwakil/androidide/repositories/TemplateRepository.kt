package dev.mutwakil.androidide.repositories

import dev.mutwakil.androidide.templates.impl.zip.AitFormat
import dev.mutwakil.androidide.templates.impl.zip.AitTemplateInfo
import dev.mutwakil.androidide.templates.impl.zip.AitTemplateReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A `.ait` file and the templates in it. */
class TemplateArchive(
	val file: File,
	val templates: List<AitTemplateInfo>,
	/** In the templates folder, so the new project screen offers it. */
	val isInstalled: Boolean,
) {
	val isFromPlugin: Boolean
		get() = isInstalled && file.name.startsWith(PLUGIN_PREFIX)

	private companion object {
		/** Given to the templates a plugin brings, by the plugin manager. */
		private const val PLUGIN_PREFIX = "plugin_"
	}
}

/** Where an archive called [name] is installed. Only files with this extension are listed. */
fun templateArchiveFile(
	templatesDir: File,
	name: String,
): File = File(templatesDir, "$name.${AitFormat.EXTENSION}")

/** The `.ait` files the user can use: the installed ones, then those in Downloads that are not installed. */
class TemplateRepository(
	private val templatesDir: () -> File?,
	private val downloadsDir: File,
) {
	suspend fun list(): List<TemplateArchive> =
		withContext(Dispatchers.IO) {
			val installed = archivesIn(templatesDir(), isInstalled = true)
			val installedNames = installed.mapTo(HashSet()) { it.file.name.lowercase() }
			installed + archivesIn(downloadsDir, isInstalled = false).filter { it.file.name.lowercase() !in installedNames }
		}

	/** Whether the file is gone. The one in Downloads, if any, stays. */
	suspend fun uninstall(archive: TemplateArchive): Boolean =
		withContext(Dispatchers.IO) { archive.isInstalled && (archive.file.delete() || !archive.file.exists()) }

	/** Files without a readable template are left out. */
	private fun archivesIn(
		directory: File?,
		isInstalled: Boolean,
	): List<TemplateArchive> =
		directory
			?.listFiles { file -> file.isFile && file.extension.equals(AitFormat.EXTENSION, ignoreCase = true) }
			.orEmpty()
			.sortedBy { it.name.lowercase() }
			.map { TemplateArchive(it, AitTemplateReader.read(it), isInstalled) }
			.filter { it.templates.isNotEmpty() }
}
