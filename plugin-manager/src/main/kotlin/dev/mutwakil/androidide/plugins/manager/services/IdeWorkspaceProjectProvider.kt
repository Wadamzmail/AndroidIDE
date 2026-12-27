

package dev.mutwakil.androidide.plugins.manager.services

import dev.mutwakil.androidide.plugins.extensions.IModule
import dev.mutwakil.androidide.plugins.extensions.IProject
import dev.mutwakil.androidide.plugins.extensions.ModuleType
import dev.mutwakil.androidide.plugins.extensions.ProjectType
import dev.mutwakil.androidide.plugins.extensions.SourceSet
import dev.mutwakil.androidide.preferences.internal.GeneralPreferences
import java.io.File

/**
 * AndroidIDE-specific implementation of ProjectProvider that integrates with
 * the actual AndroidIDE project management system.
 */
class IdeWorkspaceProjectProvider : IdeProjectServiceImpl.ProjectProvider {
	override fun getCurrentProject(): IProject? =
		try {
			// Get the current project path from preferences, same approach as MainActivity
			val projectPath = GeneralPreferences.lastOpenedProject

			if (projectPath.isNotEmpty() && projectPath != GeneralPreferences.NO_OPENED_PROJECT) {
				val projectDir = File(projectPath)
				if (projectDir.exists()) {
					AndroidIDEProject(
						name = projectDir.name,
						rootDir = projectDir,
						type =
							when {
								hasAndroidModule(projectDir) -> ProjectType.ANDROID_APP
								else -> ProjectType.GRADLE_PLUGIN
							},
					)
				} else {
					null
				}
			} else {
				null
			}
		} catch (_: Exception) {
			// If preferences access fails, return null
			null
		}

	override fun getAllProjects(): List<IProject> {
		// AndroidIDE typically works with one project at a time
		// Return the current project as a single-item list
		val currentProject = getCurrentProject()
		return if (currentProject != null) {
			listOf(currentProject)
		} else {
			emptyList()
		}
	}

	override fun getProjectByPath(path: File): IProject? {
		if (!path.exists() || !path.isDirectory) {
			return null
		}

		// Check if the given path matches the current project's path
		val currentProject = getCurrentProject()
		if (currentProject != null && currentProject.rootDir.absolutePath == path.absolutePath) {
			return currentProject
		}

		// If not the current project, check if it's a valid Android project
		return if (hasAndroidModule(path)) {
			AndroidIDEProject(
				name = path.name,
				rootDir = path,
				type = ProjectType.ANDROID_APP,
			)
		} else {
			null
		}
	}

	private fun hasAndroidModule(dir: File): Boolean {
		val hasGradleFiles =
			listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")
				.any { File(dir, it).exists() }
		val hasAppModule = File(dir, "app").let { it.exists() && it.isDirectory }

		return hasGradleFiles && hasAppModule
	}
}

/**
 * Implementation of IProject for AndroidIDE projects
 */
private class AndroidIDEProject(
	override val name: String,
	override val rootDir: File,
	override val type: ProjectType,
) : IProject {
	override fun getModules(): List<IModule> {
		val modules = mutableListOf<IModule>()

		// Check for app module
		val appDir = File(rootDir, "app")
		if (appDir.exists() && appDir.isDirectory) {
			modules.add(
				AndroidIDEModule(
					name = "app",
					type = ModuleType.ANDROID_APP,
					projectDir = appDir,
				),
			)
		}

		// TODO: Scan for additional modules in settings.gradle

		return modules
	}

	override fun getBuildFiles(): List<File> {
		val buildFiles = mutableListOf<File>()

		// Root build files
		listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle").forEach { fileName ->
			val file = File(rootDir, fileName)
			if (file.exists()) {
				buildFiles.add(file)
			}
		}

		// Module build files
		getModules().forEach { module ->
			listOf("build.gradle.kts", "build.gradle").forEach { fileName ->
				val file = File(module.projectDir, fileName)
				if (file.exists()) {
					buildFiles.add(file)
				}
			}
		}

		return buildFiles
	}
}

/**
 * Implementation of IModule for AndroidIDE modules
 */
private class AndroidIDEModule(
	override val name: String,
	override val type: ModuleType,
	override val projectDir: File,
) : IModule {
	override fun getSourceSets(): List<SourceSet> {
		val sourceSets = mutableListOf<SourceSet>()

		// Main source set
		val mainSrcDir = File(projectDir, "src/main/java")
		val mainKotlinDir = File(projectDir, "src/main/kotlin")
		val mainResDir = File(projectDir, "src/main/res")

		val mainSrcDirs = mutableListOf<File>()
		if (mainSrcDir.exists()) mainSrcDirs.add(mainSrcDir)
		if (mainKotlinDir.exists()) mainSrcDirs.add(mainKotlinDir)

		val mainResDirs = mutableListOf<File>()
		if (mainResDir.exists()) mainResDirs.add(mainResDir)

		if (mainSrcDirs.isNotEmpty()) {
			sourceSets.add(
				SourceSet(
					name = "main",
					srcDirs = mainSrcDirs,
					resourceDirs = mainResDirs,
				),
			)
		}

		// Test source set
		val testSrcDir = File(projectDir, "src/test/java")
		val testKotlinDir = File(projectDir, "src/test/kotlin")

		val testSrcDirs = mutableListOf<File>()
		if (testSrcDir.exists()) testSrcDirs.add(testSrcDir)
		if (testKotlinDir.exists()) testSrcDirs.add(testKotlinDir)

		if (testSrcDirs.isNotEmpty()) {
			sourceSets.add(
				SourceSet(
					name = "test",
					srcDirs = testSrcDirs,
					resourceDirs = emptyList(),
				),
			)
		}

		return sourceSets
	}
}
