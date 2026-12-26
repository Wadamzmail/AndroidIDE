package dev.mutwakil.androidide.gradle

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.tooling.api.LogSenderConfig._PROPERTY_IS_TEST_ENV
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.internal.PluginUnderTestMetadataReading
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LogSenderPluginTest {
	@TempDir
	lateinit var dir: File

	@Test
	fun `only debuggable variants get the published LogSender`() {
		val project = writeAppDependingOnLibrary(libraryNamespace = "com.example.lib")

		val output = build(project)

		assertThat(output).doesNotContain(PROJECT_USED)
		assertThat(mergedManifest(project, "debug")).contains(PUBLISHED_MARKER)
		assertThat(mergedManifest(project, "release")).doesNotContain(PUBLISHED_MARKER)
	}

	/** AndroidIDE builds itself this way. AGP 9 fails the manifest merge on two libraries with one namespace. */
	@Test
	fun `an app that depends on the LogSender project does not get the published one too`() {
		val project = writeAppDependingOnLibrary(libraryNamespace = LogSenderPlugin.LOGSENDER_NAMESPACE)

		val output = build(project)

		assertThat(output).contains(PROJECT_USED)
		assertThat(mergedManifest(project, "debug")).doesNotContain(PUBLISHED_MARKER)
	}

	/** ProjectDependency.getPath() arrived in Gradle 8.11; user projects may run an older one. */
	@Test
	fun `the LogSender project is found on Gradle before 8_11`() {
		val project =
			writeAppDependingOnLibrary(libraryNamespace = LogSenderPlugin.LOGSENDER_NAMESPACE, agpVersion = "8.7.3")

		val output = build(project, gradleVersion = "8.10.2")

		assertThat(output).contains(PROJECT_USED)
		assertThat(mergedManifest(project, "debug")).doesNotContain(PUBLISHED_MARKER)
	}

	private fun build(
		project: File,
		gradleVersion: String? = null,
	): String =
		GradleRunner
			.create()
			.withProjectDir(project)
			.withArguments(
				":app:processDebugMainManifest",
				":app:processReleaseMainManifest",
				"-P$_PROPERTY_IS_TEST_ENV=true",
				"--stacktrace",
			).apply { gradleVersion?.let(::withGradleVersion) }
			.build()
			.output

	private fun writeAppDependingOnLibrary(
		libraryNamespace: String,
		agpVersion: String = BuildInfo.AGP_VERSION_LATEST,
	): File {
		val repository = writePublishedLogSender()
		val pluginClasspath =
			PluginUnderTestMetadataReading.readImplementationClasspath().joinToString { "\"${it.invariantSeparatorsPath}\"" }

		val project = File(dir, "project")
		File(project, "settings.gradle.kts").write(
			"""
			pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
			dependencyResolutionManagement {
				repositories {
					maven { url = uri("${repository.toURI()}") }
					google()
					mavenCentral()
				}
			}
			rootProject.name = "logsender-test"
			include(":app", ":lib")
			""",
		)
		File(project, "build.gradle.kts").write(
			"""
			buildscript { dependencies { classpath(files($pluginClasspath)) } }
			plugins {
				id("com.android.application") version "$agpVersion" apply false
				id("com.android.library") version "$agpVersion" apply false
			}
			// As the init script does it: after the build script, before AGP's own afterEvaluate.
			project(":app") { afterEvaluate { pluginManager.apply("${BuildInfo.MVN_GROUP_ID}.logsender") } }
			""",
		)
		writeModule(
			File(project, "app"),
			plugin = "com.android.application",
			namespace = "com.example.app",
			rest = "dependencies { implementation(project(\":lib\")) }",
		)
		writeModule(File(project, "lib"), plugin = "com.android.library", namespace = libraryNamespace, rest = "")
		return project
	}

	private fun writeModule(
		module: File,
		plugin: String,
		namespace: String,
		rest: String,
	) {
		File(module, "src/main/AndroidManifest.xml").write("<manifest />")
		File(module, "build.gradle.kts").write(
			"""
			plugins { id("$plugin") }
			android {
				namespace = "$namespace"
				compileSdk = 36
				defaultConfig { minSdk = 21 }
			}
			$rest
			""",
		)
	}

	/** A Maven repository whose LogSender asks for [PUBLISHED_MARKER], under each version the plugin may ask for. */
	private fun writePublishedLogSender(): File {
		val repository = File(dir, "repository")
		val group = "${BuildInfo.MVN_GROUP_ID}.$LIB_GROUP_LOGGING"
		for (version in setOf(BuildInfo.VERSION_NAME_SIMPLE, BuildInfo.VERSION_NAME_DOWNLOAD)) {
			val module = File(repository, "${group.replace('.', '/')}/logsender/$version")
			File(module, "logsender-$version.pom").write(
				"""
				<project>
					<modelVersion>4.0.0</modelVersion>
					<groupId>$group</groupId>
					<artifactId>logsender</artifactId>
					<version>$version</version>
					<packaging>aar</packaging>
				</project>
				""",
			)
			val manifest =
				"<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
					"package=\"${LogSenderPlugin.LOGSENDER_NAMESPACE}\">" +
					"<uses-permission android:name=\"$PUBLISHED_MARKER\" /></manifest>"
			File(module, "logsender-$version.aar").writeBytes(
				zip("AndroidManifest.xml" to manifest.toByteArray(), "classes.jar" to zip("META-INF/" to ByteArray(0))),
			)
		}
		return repository
	}

	private fun mergedManifest(
		project: File,
		variant: String,
	): String =
		File(project, "app/build/intermediates/merged_manifest/$variant")
			.walk()
			.single { it.name == "AndroidManifest.xml" }
			.readText()

	private fun File.write(text: String) {
		parentFile.mkdirs()
		writeText(text.trimIndent().trim() + "\n")
	}

	private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
		val bytes = ByteArrayOutputStream()
		ZipOutputStream(bytes).use { zip ->
			for ((name, content) in entries) {
				zip.putNextEntry(ZipEntry(name))
				zip.write(content)
				zip.closeEntry()
			}
		}
		return bytes.toByteArray()
	}

	private companion object {
		const val PUBLISHED_MARKER = "com.example.permission.FROM_PUBLISHED_LOGSENDER"
		const val PROJECT_USED = "Using ':lib' for LogSender in project ':app'"
	}
}
