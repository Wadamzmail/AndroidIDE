package dev.mutwakil.androidide.filetree

import androidx.annotation.DrawableRes
import java.io.File

/** The texts of the nodes that are not named after a file. */
data class FileTreeLabels(
	val gradleScripts: String = "Gradle Scripts",
	val project: (String) -> String = { "Project: $it" },
	val module: (String) -> String = { "Module: $it" },
	val projectSettings: String = "Project Settings",
	val projectProperties: String = "Project Properties",
	val gradleVersion: String = "Gradle Version",
	val versionCatalog: String = "Version Catalog",
	val localProperties: String = "SDK Location",
	val shrinkerRules: (String) -> String = { "ProGuard Rules for $it" },
)

internal class AndroidViewReader(
	private val project: File,
	private val labels: FileTreeLabels,
) : FileTreeReader {
	override fun roots(): List<FileTreeNode> {
		val modules = ProjectLayout.modulesOf(project)
		// Without modules there is nothing to arrange
		if (modules.isEmpty()) return ProjectViewReader(project).roots()
		val named = modules.map { nameOf(it) to it }.sortedWith(compareBy(NameOrder) { it.first })
		return named.map { (name, module) -> moduleNode(name, module) } + gradleScripts(named)
	}

	private fun nameOf(module: File): String = if (module == project) project.name else module.relativeTo(project).invariantSeparatorsPath.replace('/', ':')

	private fun moduleNode(
		name: String,
		module: File,
	): FileTreeNode {
		// The name of the project can be that of a module
		val id = if (module == project) "android" else "android/${module.relativeTo(project).invariantSeparatorsPath}"
		return FileTreeNode(id, name, ProjectLayout.iconOfModule(module), module, isBold = true, covers = listOf(File(module, "src")))
			.with { partsOf(id, module) }
	}

	private fun partsOf(
		parent: String,
		module: File,
	): List<FileTreeNode> {
		val sourceSets = ProjectLayout.sourceSetsOf(module)
		return listOfNotNull(manifests(parent, sourceSets), sources(parent, sourceSets)) +
			MERGED.mapNotNull { merged(parent, it, sourceSets) } +
			listOfNotNull(resources(parent, sourceSets))
	}

	private fun manifests(
		parent: String,
		sourceSets: List<File>,
	): FileTreeNode? {
		val files = sourceSets.map { it to File(it, "AndroidManifest.xml") }.filter { it.second.isFile }
		if (files.isEmpty()) return null
		return group(parent, "manifests", R.drawable.file_tree_folder, null, files.map { it.second }) { id ->
			files.map { (sourceSet, file) -> DiskNodes.file(file, ProjectLayout.noteOf(sourceSet)) }
		}
	}

	private fun sources(
		parent: String,
		sourceSets: List<File>,
	): FileTreeNode? {
		val roots = sourceSets.map { set -> set to ProjectLayout.SOURCES.map { File(set, it) }.filter { it.isDirectory } }.filter { it.second.isNotEmpty() }
		if (roots.isEmpty()) return null
		return group(parent, "kotlin+java", R.drawable.file_tree_source_root, roots.first().second.first(), roots.flatMap { it.second }) { id ->
			roots.flatMap { (sourceSet, directories) -> DiskNodes.packages(id, directories, ProjectLayout.noteOf(sourceSet)) }
		}
	}

	private fun merged(
		parent: String,
		name: String,
		sourceSets: List<File>,
	): FileTreeNode? {
		val directories = sourceSets.map { it to File(it, name) }.filter { it.second.isDirectory }
		if (directories.isEmpty()) return null
		val icon = ProjectLayout.iconOfDirectory(directories.first().second)
		return group(parent, name, icon, directories.first().second, directories.map { it.second }) { id ->
			directories.flatMap { (sourceSet, directory) ->
				val note = ProjectLayout.noteOf(sourceSet)
				val listing = Listing(directory)
				listing.directories.map { DiskNodes.directory(id, it, note) } + listing.files.map { DiskNodes.file(it, note) }
			}
		}
	}

	/** The resources of all source sets by their type, and those of a type by their name. */
	private fun resources(
		parent: String,
		sourceSets: List<File>,
	): FileTreeNode? {
		val roots = sourceSets.map { File(it, "res") }.filter { it.isDirectory }
		if (roots.isEmpty()) return null
		return group(parent, "res", R.drawable.file_tree_resources_root, roots.first(), roots) { id ->
			val listing = Listing(roots)
			val types = listing.directories.groupBy { it.name.substringBefore('-') }.toSortedMap(NameOrder)
			types.map { (type, directories) -> resourceType(id, type, directories) } + listing.files.map { DiskNodes.file(it, noteOfResource(it)) }
		}
	}

	private fun resourceType(
		parent: String,
		type: String,
		directories: List<File>,
	): FileTreeNode {
		val directory = directories.firstOrNull { it.name == type } ?: directories.first()
		return group(parent, type, R.drawable.file_tree_folder, directory, directories) { id ->
			val byName = Listing(directories).files.groupBy { it.name.substringBefore('.') }
			byName.map { (name, files) ->
				if (files.size == 1) return@map DiskNodes.file(files.single(), noteOfResource(files.single()))
				group(id, name, FileIcons.of(files.first().name), null, files, files.size.toString()) { group ->
					files.map { DiskNodes.file(it, noteOfResource(it)) }
				}
			}
		}
	}

	/** The qualifiers and the source set of a resource, as in "night, debug". */
	private fun noteOfResource(file: File): String? {
		val isInType = file.parentFile?.name != "res"
		val qualifiers = if (isInType) file.parentFile?.name?.substringAfter('-', "") else ""
		val sourceSet = (if (isInType) file.parentFile?.parentFile else file.parentFile)?.parentFile?.let(ProjectLayout::noteOf)
		return listOfNotNull(qualifiers?.ifEmpty { null }, sourceSet).joinToString().ifEmpty { null }
	}

	private fun gradleScripts(modules: List<Pair<String, File>>): FileTreeNode {
		val scripts =
			buildList<Pair<File, String>> {
				fun add(
					directory: File,
					name: String,
					note: String,
				) {
					val file = File(directory, name)
					if (file.isFile && none { it.first == file }) add(file to note)
				}

				ProjectLayout.buildFileOf(project)?.let { add(project, it.name, labels.project(project.name)) }
				for ((name, module) in modules) ProjectLayout.buildFileOf(module)?.let { add(module, it.name, labels.module(":$name")) }
				for ((name, module) in modules) {
					val rules = Listing(module).files.filter { it.extension == "pro" }
					rules.forEach { add(module, it.name, labels.shrinkerRules(":$name")) }
				}
				add(project, "gradle.properties", labels.projectProperties)
				add(project, "gradle/wrapper/gradle-wrapper.properties", labels.gradleVersion)
				for (catalog in Listing(File(project, "gradle")).files) {
					if (catalog.name.endsWith(".versions.toml")) add(catalog to labels.versionCatalog)
				}
				add(project, "local.properties", labels.localProperties)
				add(project, "settings.gradle.kts", labels.projectSettings)
				add(project, "settings.gradle", labels.projectSettings)
			}
		return group("android scripts", labels.gradleScripts, R.drawable.file_tree_file_gradle, null, scripts.map { it.first }) { id ->
			scripts.map { (file, note) -> DiskNodes.file(file, note) }
		}
	}

	private fun group(
		parent: String,
		name: String,
		@DrawableRes icon: Int,
		file: File?,
		covers: List<File>,
		note: String? = null,
		children: (id: String) -> List<FileTreeNode>,
	): FileTreeNode {
		// What a note counts can change while the group stays the same
		val id = "$parent/$name/"
		return FileTreeNode(id, name, icon, file, note, covers = covers, isWhole = covers.singleOrNull() == file).with { children(id) }
	}

	private companion object {
		/** Directories of source sets that are shown with their files as they are, but for all source sets at once. */
		val MERGED = listOf("cpp", "aidl", "assets", "baselineProfiles", "jniLibs", "ml", "resources")
	}
}
