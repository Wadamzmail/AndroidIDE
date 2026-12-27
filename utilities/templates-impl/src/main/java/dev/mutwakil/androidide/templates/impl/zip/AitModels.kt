package dev.mutwakil.androidide.templates.impl.zip

import java.io.File

/**
 * The `.ait` archive format: `templates.json` lists the templates of the archive, each in its own
 * directory with `template/template.json`, an optional `template/thumb.png` and `template/extensions.jar`.
 * Entries ending in `.peb` are rendered with Pebble, every other entry is copied as it is.
 */
object AitFormat {
	const val EXTENSION = "ait"
	const val ARCHIVE_JSON = "templates.json"
	const val META_FOLDER = "template"
	const val META_JSON = "template.json"
	const val META_THUMBNAIL = "thumb.png"
	const val META_EXTENSION_JAR = "extensions.jar"
	const val TEMPLATE_SUFFIX = ".peb"

	const val KEY_PACKAGE_NAME = "PACKAGE_NAME"
	const val KEY_APP_NAME = "APP_NAME"
	const val KEY_CLASS_NAME = "CLASS_NAME"
	const val KEY_SAVE_LOCATION = "SAVE_LOCATION"
	const val KEY_AGP_VERSION = "AGP_VERSION"
	const val KEY_KOTLIN_VERSION = "KOTLIN_VERSION"
	const val KEY_GRADLE_VERSION = "GRADLE_VERSION"
	const val KEY_LANGUAGE = "LANGUAGE"
	const val KEY_COMPILE_SDK = "COMPILE_SDK"
	const val KEY_MIN_SDK = "MIN_SDK"
	const val KEY_TARGET_SDK = "TARGET_SDK"
	const val KEY_JAVA_SOURCE_COMPAT = "JAVA_SOURCE_COMPAT"
	const val KEY_JAVA_TARGET_COMPAT = "JAVA_TARGET_COMPAT"
	const val KEY_JAVA_TARGET = "JAVA_TARGET"

	// Named by the archives built for Code on the Go; kept so that they render unchanged.
	const val KEY_AIT_PATH = "COGO_AIT_PATH"
	const val KEY_AIT_DIRECTORY = "COGO_AIT_DIRECTORY"
}

data class TemplatesIndex(
	val templates: List<TemplateRef>? = null,
)

data class TemplateRef(
	val path: String? = null,
	val experimental: Boolean = false,
)

data class TemplateJson(
	val name: String? = null,
	val description: String? = null,
	val version: String? = null,
	val defaultAppName: String? = null,
	val parameters: ParametersJson? = null,
	val system: SystemParametersJson? = null,
	val ide: IdeOptionsJson? = null,
)

/** What a template asks of AndroidIDE's wizard beyond the parameters above. Other IDEs ignore it. */
data class IdeOptionsJson(
	/** The template has both Gradle DSLs, under `USE_KTS` and `USE_GROOVY` directories. */
	val gradleDsl: Boolean = false,
	/** A project with native code: needs an NDK, and offers CMake or ndk-build and C or C++. */
	val native: Boolean = false,
	/** A GameActivity project, which has to be saved in the IDE's home directory. */
	val gameActivity: Boolean = false,
)

data class ParametersJson(
	val required: RequiredParametersJson? = null,
	val optional: OptionalParametersJson? = null,
	val user: UserParametersJson? = null,
)

data class RequiredParametersJson(
	val appName: IdentifierJson? = null,
	val packageName: IdentifierJson? = null,
	val saveLocation: IdentifierJson? = null,
)

data class OptionalParametersJson(
	val language: IdentifierJson? = null,
	val minsdk: IdentifierJson? = null,
)

data class SystemParametersJson(
	val agpVersion: IdentifierJson? = null,
	val kotlinVersion: IdentifierJson? = null,
	val gradleVersion: IdentifierJson? = null,
	val compileSdk: IdentifierJson? = null,
	val targetSdk: IdentifierJson? = null,
	val javaSourceCompat: IdentifierJson? = null,
	val javaTargetCompat: IdentifierJson? = null,
	val javaTarget: IdentifierJson? = null,
)

data class IdentifierJson(
	val identifier: String? = null,
)

data class UserParametersJson(
	val text: List<TextParameterJson>? = null,
	val checkbox: List<CheckboxParameterJson>? = null,
)

data class TextParameterJson(
	val label: String? = null,
	val identifier: String? = null,
	val default: String? = null,
)

data class CheckboxParameterJson(
	val label: String? = null,
	val identifier: String? = null,
	val default: Boolean? = null,
)

/** One template of a `.ait` archive. */
class AitTemplateInfo(
	val archive: File,
	val basePath: String,
	val meta: TemplateJson,
	val thumbnail: ByteArray?,
) {
	val name: String
		get() = meta.name?.takeIf { it.isNotBlank() } ?: basePath
}

/** What the user chose for the project being created. */
data class AitProjectConfig(
	val projectName: String,
	val projectDir: File,
	val packageName: String,
	/** `kotlin` or `java`. */
	val language: String,
	val minSdk: Int,
	/** Values of the template's own parameters, by identifier: a String or a Boolean. */
	val userValues: Map<String, Any> = emptyMap(),
)
