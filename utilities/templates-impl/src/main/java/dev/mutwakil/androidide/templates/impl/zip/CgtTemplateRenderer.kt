package dev.mutwakil.androidide.templates.impl.zip

import dalvik.system.DexClassLoader
import dev.mutwakil.androidide.templates.ANDROID_GRADLE_PLUGIN_VERSION
import dev.mutwakil.androidide.templates.COMPILE_SDK_VERSION
import dev.mutwakil.androidide.templates.GRADLE_DISTRIBUTION_VERSION
import dev.mutwakil.androidide.templates.JAVA_SOURCE_VERSION
import dev.mutwakil.androidide.templates.JAVA_TARGET_VERSION
import dev.mutwakil.androidide.templates.KOTLIN_VERSION
import dev.mutwakil.androidide.templates.ProjectTemplatePebble
import dev.mutwakil.androidide.templates.TARGET_SDK_VERSION
import io.pebbletemplates.pebble.PebbleEngine
import io.pebbletemplates.pebble.extension.Extension
import org.slf4j.LoggerFactory
import java.io.File
import java.io.StringWriter
import java.util.ServiceLoader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Creates a project from a `.cgt` template.
 *
 * @param codeCacheDir Where the Pebble extensions an archive may carry are unpacked and compiled.
 * Without it they are not loaded.
 */
class CgtTemplateRenderer(
	private val codeCacheDir: File? = null,
) {
	companion object {
		private val log = LoggerFactory.getLogger(CgtTemplateRenderer::class.java)
		private val CLASS_NAME_PATTERN = Regex("[^a-zA-Z0-9]")
	}

	/**
	 * Renders [template] into [CgtProjectConfig.projectDir]. On failure the partial project is
	 * deleted and the error rethrown.
	 */
	fun render(
		template: CgtTemplateInfo,
		config: CgtProjectConfig,
	) {
		val projectDir = config.projectDir
		require(!projectDir.exists() || projectDir.list().isNullOrEmpty()) { "Project directory already exists" }
		try {
			check(projectDir.isDirectory || projectDir.mkdirs()) { "Cannot create $projectDir" }
			renderEntries(template, config, projectDir.canonicalFile)
		} catch (e: Throwable) {
			if (!projectDir.deleteRecursively()) log.warn("Could not remove the partial project {}", projectDir)
			throw e
		}
	}

	private fun renderEntries(
		template: CgtTemplateInfo,
		config: CgtProjectConfig,
		projectRoot: File,
	) {
		val flags = config.userValues.filterValues { it is Boolean }.mapValues { it.value as Boolean }
		val required = template.meta.parameters?.required
		val packagePlaceholder = required?.packageName?.identifier.orDefault(CgtFormat.KEY_PACKAGE_NAME)
		val className = config.projectName.replace(CLASS_NAME_PATTERN, "")
		val variables = variables(template, config, className)

		ZipFile(template.archive).use { zip ->
			val builder = ProjectTemplatePebble.engineBuilder()
			extensions(zip, template).forEach { builder.extension(it) }
			val engine = builder.build()

			val prefix = "${template.basePath}/"
			val hasLanguageChoice =
				template.meta.parameters
					?.optional
					?.language != null
			for (entry in zip.entries()) {
				if (!entry.name.startsWith(prefix) || entry.name == prefix) continue
				if (entry.name.startsWith("$prefix${CgtFormat.META_FOLDER}/")) continue
				if (hasLanguageChoice && isOtherLanguage(entry.name, config.language)) continue

				val kept = dropFlagSegments(entry.name, flags) ?: continue
				val relative =
					kept
						.removePrefix(prefix)
						.removeSuffix(CgtFormat.TEMPLATE_SUFFIX)
						.replace(packagePlaceholder, config.packageName.replace('.', '/'))
						.replace(CgtFormat.KEY_CLASS_NAME, className)
				val target = File(projectRoot, relative).canonicalFile
				require(target.toPath().startsWith(projectRoot.toPath())) { "Entry escapes the project: ${entry.name}" }

				if (entry.isDirectory) {
					target.mkdirs()
				} else {
					write(zip, entry, target, engine, variables)
				}
			}
		}
	}

	private fun write(
		zip: ZipFile,
		entry: ZipEntry,
		target: File,
		engine: PebbleEngine,
		variables: Map<String, Any>,
	) {
		target.parentFile?.mkdirs()
		try {
			zip.getInputStream(entry).use { input ->
				if (entry.name.endsWith(CgtFormat.TEMPLATE_SUFFIX)) {
					val source = input.bufferedReader().readText()
					val output = StringWriter()
					engine.getTemplate(source).evaluate(output, variables)
					target.writeText(output.toString())
				} else {
					target.outputStream().use { input.copyTo(it) }
				}
			}
		} catch (e: Exception) {
			throw IllegalStateException("Failed to process ${entry.name}: ${e.message}", e)
		}
	}

	private fun variables(
		template: CgtTemplateInfo,
		config: CgtProjectConfig,
		className: String,
	): Map<String, Any> {
		val parameters = template.meta.parameters
		val system = template.meta.system
		val compileSdk = COMPILE_SDK_VERSION.api.toString()
		return buildMap {
			put(
				parameters
					?.required
					?.appName
					?.identifier
					.orDefault(CgtFormat.KEY_APP_NAME),
				config.projectName,
			)
			put(
				parameters
					?.required
					?.packageName
					?.identifier
					.orDefault(CgtFormat.KEY_PACKAGE_NAME),
				config.packageName,
			)
			put(
				parameters
					?.required
					?.saveLocation
					?.identifier
					.orDefault(CgtFormat.KEY_SAVE_LOCATION),
				config.projectDir.toString(),
			)
			put(
				parameters
					?.optional
					?.language
					?.identifier
					.orDefault(CgtFormat.KEY_LANGUAGE),
				config.language,
			)
			put(
				parameters
					?.optional
					?.minsdk
					?.identifier
					.orDefault(CgtFormat.KEY_MIN_SDK),
				config.minSdk.toString(),
			)
			put(system?.agpVersion?.identifier.orDefault(CgtFormat.KEY_AGP_VERSION), ANDROID_GRADLE_PLUGIN_VERSION)
			put(system?.kotlinVersion?.identifier.orDefault(CgtFormat.KEY_KOTLIN_VERSION), KOTLIN_VERSION)
			put(system?.gradleVersion?.identifier.orDefault(CgtFormat.KEY_GRADLE_VERSION), GRADLE_DISTRIBUTION_VERSION)
			put(system?.compileSdk?.identifier.orDefault(CgtFormat.KEY_COMPILE_SDK), compileSdk)
			put(
				system?.targetSdk?.identifier.orDefault(CgtFormat.KEY_TARGET_SDK),
				TARGET_SDK_VERSION.api.toString(),
			)
			put(
				system?.javaSourceCompat?.identifier.orDefault(CgtFormat.KEY_JAVA_SOURCE_COMPAT),
				"JavaVersion.VERSION_$JAVA_SOURCE_VERSION",
			)
			put(
				system?.javaTargetCompat?.identifier.orDefault(CgtFormat.KEY_JAVA_TARGET_COMPAT),
				"JavaVersion.VERSION_$JAVA_TARGET_VERSION",
			)
			put(system?.javaTarget?.identifier.orDefault(CgtFormat.KEY_JAVA_TARGET), JAVA_TARGET_VERSION)
			putAll(config.userValues)
			put(CgtFormat.KEY_CLASS_NAME, className)
			put(CgtFormat.KEY_CGT_PATH, template.archive.absolutePath)
			put(CgtFormat.KEY_CGT_DIRECTORY, template.basePath)
		}
	}

	private fun String?.orDefault(default: String): String = if (isNullOrBlank()) default else this

	private fun isOtherLanguage(
		name: String,
		language: String,
	): Boolean {
		val extension = name.removeSuffix(CgtFormat.TEMPLATE_SUFFIX).substringAfterLast('.', "").lowercase()
		return extension == if (language == "kotlin") "java" else "kt"
	}

	/** A directory named after a checkbox is dropped from the path, or with everything in it if unchecked. */
	private fun dropFlagSegments(
		name: String,
		flags: Map<String, Boolean>,
	): String? {
		val kept = mutableListOf<String>()
		for (segment in name.split('/').filter { it.isNotEmpty() }) {
			when (flags[segment]) {
				null -> kept += segment
				true -> Unit
				false -> return null
			}
		}
		return kept.joinToString("/")
	}

	private fun extensions(
		zip: ZipFile,
		template: CgtTemplateInfo,
	): List<Extension> {
		val entry = zip.getEntry(CgtFormat.META_EXTENSION_JAR) ?: return emptyList()
		val cache = codeCacheDir ?: return emptyList()
		return try {
			val jar = File.createTempFile("cgt_ext_", ".jar", cache)
			zip.getInputStream(entry).use { input -> jar.outputStream().use { input.copyTo(it) } }
			// Android refuses to load a writable dex file.
			jar.setReadOnly()
			val loader = DexClassLoader(jar.absolutePath, cache.absolutePath, null, javaClass.classLoader)
			ServiceLoader.load(Extension::class.java, loader).toList()
		} catch (e: Throwable) {
			log.error("Failed to load the Pebble extensions of {}", template.archive, e)
			emptyList()
		}
	}
}
