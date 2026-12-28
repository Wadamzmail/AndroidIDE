package dev.mutwakil.androidide.gradle

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.tooling.api.LogSenderConfig._PROPERTY_IS_TEST_ENV
import dev.mutwakil.androidide.tooling.api.LogSenderConfig._PROPERTY_MAVEN_LOCAL_REPOSITORY
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipOutputStream

/** Runs a build the way the IDE does: with only the one jar it ships on the init script's classpath. */
class InitScriptTest {
	@TempDir
	lateinit var dir: File

	@Test
	fun `the shipped jar needs nothing else`() {
		val plugin = File(System.getProperty("androidide.bundledPlugin"))
		val initScript = File(dir, "init.gradle")
		// As GenerateInitScriptTask writes it.
		initScript.writeText(
			"""
			initscript {
				repositories { flatDir { dirs '${plugin.parentFile.invariantSeparatorsPath}', 'plugin' } }
				dependencies { classpath name: '${plugin.nameWithoutExtension}' }
			}
			apply plugin: dev.mutwakil.androidide.gradle.AndroidIDEInitScriptPlugin
			""".trimIndent(),
		)
		val project = File(dir, "project").apply { mkdirs() }
		File(project, "settings.gradle").writeText("rootProject.name = 'app'")
		File(project, "build.gradle").writeText("")

		val output =
			GradleRunner
				.create()
				.withProjectDir(project)
				.withArguments(
					"help",
					"--init-script",
					initScript.path,
					"-P$_PROPERTY_IS_TEST_ENV=true",
					"-P$_PROPERTY_MAVEN_LOCAL_REPOSITORY=${writePublishedPlugin().path}",
					"--stacktrace",
				).build()
				.output

		assertThat(output).contains("BUILD SUCCESSFUL")
	}

	/** An empty plugin for the root project, under each version that may be asked for. */
	private fun writePublishedPlugin(): File {
		val repository = File(dir, "repository")
		val group = "${BuildInfo.MVN_GROUP_ID}.$LIB_GROUP_TOOLING"
		for (version in setOf(BuildInfo.VERSION_NAME_SIMPLE, BuildInfo.VERSION_NAME_DOWNLOAD)) {
			val module = File(repository, "${group.replace('.', '/')}/plugin/$version").apply { mkdirs() }
			File(module, "plugin-$version.pom").writeText(
				"<project><modelVersion>4.0.0</modelVersion><groupId>$group</groupId>" +
					"<artifactId>plugin</artifactId><version>$version</version></project>",
			)
			ZipOutputStream(File(module, "plugin-$version.jar").outputStream()).close()
		}
		return repository
	}
}
