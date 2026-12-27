package dev.mutwakil.androidide.plugins.manager.project

import dev.mutwakil.androidide.utils.Environment
import org.slf4j.LoggerFactory
import java.io.File

class PluginProjectManager private constructor() {
	companion object {
		private val log = LoggerFactory.getLogger(PluginProjectManager::class.java)

		@Volatile
		private var instance: PluginProjectManager? = null

		fun getInstance(): PluginProjectManager =
			instance ?: synchronized(this) {
				instance ?: PluginProjectManager().also { instance = it }
			}

		private const val PLUGIN_AIT_PREFIX = "plugin_"
		private const val AIT_EXTENSION = "ait"
	}

	private var templateReloadListener: (() -> Unit)? = null

	fun setTemplateReloadListener(listener: (() -> Unit)?) {
		this.templateReloadListener = listener
	}

	fun extractBundledAitTemplates(
		pluginId: String,
		classLoader: ClassLoader,
	) {
		val searchPaths = listOf("templates/", "assets/templates/")

		val extracted =
			searchPaths.flatMap { basePath ->
				extractAitFromPath(pluginId, classLoader, basePath)
			}

		if (extracted.isNotEmpty()) {
			templateReloadListener?.invoke()
		}
	}

	private fun extractAitFromPath(
		pluginId: String,
		classLoader: ClassLoader,
		basePath: String,
	): List<File> {
		val entries =
			classLoader
				.getResourceAsStream(basePath)
				?.bufferedReader()
				?.use { it.readLines() }
				?: return emptyList()

		return entries
			.filter { it.endsWith(".$AIT_EXTENSION") }
			.mapNotNull { entry ->
				val inputStream = classLoader.getResourceAsStream("$basePath$entry") ?: return@mapNotNull null
				val destFile = File(Environment.TEMPLATES_DIR, "${PLUGIN_AIT_PREFIX}${pluginId}_$entry")

				runCatching {
					inputStream.use { input ->
						destFile.outputStream().use { output -> input.copyTo(output) }
					}
					log.info("Extracted bundled template: {} from plugin {}", entry, pluginId)
					destFile
				}.onFailure {
					log.error("Failed to extract bundled template $entry from plugin $pluginId", it)
				}.getOrNull()
			}
	}

	fun cleanupPluginTemplates(
		pluginId: String,
		otherPluginIds: Collection<String>,
	) {
		val deleted =
			Environment.TEMPLATES_DIR
				.listFiles { file -> isTemplateOf(pluginId, file.name, otherPluginIds) }
				?.count { file ->
					file.delete().also { if (it) log.debug("Cleaned up plugin template: {}", file.name) }
				}
				?: 0

		if (deleted > 0) {
			log.info("Cleaned up {} template files for plugin {}", deleted, pluginId)
			templateReloadListener?.invoke()
		}
	}
}

/**
 * Whether [fileName] in the templates folder is a template of [pluginId]: `plugin_<id>_<file>.ait`.
 * Another plugin whose ID extends this one's (`<id>_tools`) has names that start the same way, so
 * its names are excluded. Templates exist only for loaded plugins, so [otherPluginIds] is the other
 * loaded plugins. Undecidable: this plugin's own `tools_x.ait` while `<id>_tools` is loaded is
 * kept, which leaves a file behind rather than deleting another plugin's.
 */
internal fun isTemplateOf(
	pluginId: String,
	fileName: String,
	otherPluginIds: Collection<String>,
): Boolean =
	fileName.startsWith("plugin_${pluginId}_") &&
		fileName.substringAfterLast('.', "") == "ait" &&
		otherPluginIds.none { it.startsWith("${pluginId}_") && fileName.startsWith("plugin_${it}_") }
