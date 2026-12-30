package dev.mutwakil.androidide.lsp.java.compiler

import dev.mutwakil.androidide.javac.config.JavacConfigProvider
import dev.mutwakil.androidide.preferences.internal.JavaPreferences
import dev.mutwakil.androidide.projects.api.ModuleProject
import jdkx.lang.model.SourceVersion
import openjdk.tools.javac.code.Source
import openjdk.tools.javac.code.Source.Feature

/**
 * The Java version a module's sources are written in, which decides the syntax the compiler accepts
 * and the completions offered.
 *
 * @property version The feature release, one the bundled javac can compile.
 * @property isPreview Whether the preview features of [version] are enabled.
 */
data class JavaLanguageLevel(
	val version: Int,
	val isPreview: Boolean = false,
) {
	private val source: Source
		get() = Source.lookup(version.toString())

	val sourceVersion: SourceVersion
		get() = SourceVersion.valueOf("RELEASE_$version")

	/** Whether code at this level may use [feature]. */
	fun supports(feature: Feature): Boolean =
		feature.allowedInSource(source) && (isPreview || feature !in PREVIEW_FEATURES)

	/** The javac options that select this level. */
	fun compilerOptions(): List<String> =
		buildList {
			add("-source")
			add(version.toString())
			add("-target")
			add(version.toString())
			if (isPreview) {
				add("--enable-preview")
			}
		}

	companion object {
		/** The level without a module, or with a version that can't be read. */
		const val DEFAULT_VERSION = 11

		private const val MIN_VERSION = 8

		// What Preview.isPreview answers, which needs a compiler context.
		private val PREVIEW_FEATURES =
			setOf(Feature.STRING_TEMPLATES, Feature.UNNAMED_CLASSES, Feature.UNNAMED_VARIABLES)

		private val VERSION = Regex("(?:1[._])?(\\d+)")

		@JvmStatic
		fun of(module: ModuleProject?): JavaLanguageLevel =
			of(module?.compilerSettings?.sourceCompatibility, JavaPreferences.isJavaPreviewFeatureEnabled)

		/**
		 * The level of [sourceCompatibility], such as `1.8`, `17` or `VERSION_21`, within what javac supports.
		 *
		 * javac takes preview features at its own release only. A newer level than that has them on, since
		 * it has made features final that javac still calls preview.
		 */
		fun of(
			sourceCompatibility: String?,
			previewEnabled: Boolean,
		): JavaLanguageLevel {
			val max = JavacConfigProvider.MAX_SOURCE_VERSION
			val requested =
				sourceCompatibility?.let { VERSION.find(it) }?.groupValues?.get(1)?.toIntOrNull()
					?: DEFAULT_VERSION
			return JavaLanguageLevel(
				version = requested.coerceIn(MIN_VERSION, max),
				isPreview = requested > max || (requested == max && previewEnabled),
			)
		}
	}
}
