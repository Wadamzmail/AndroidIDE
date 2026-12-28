/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.lsp.xml.providers.completion.layout

import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.KT_SOURCE_FILE_INDEX_KEY
import dev.mutwakil.androidide.indexing.jvm.ModuleClasspathLookup
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.projects.api.ModuleProject
import java.io.File
import java.nio.file.Paths

/**
 * The package and class children a layout tag completer reads from a module's compile classpath.
 *
 * Narrows [ModuleClasspathLookup] to what the completers need, so a test can supply a fake without
 * a real module or a registered index.
 */
internal interface ClasspathLookup {
	/** Returns the direct subpackages of [packageName], then its top-level classes. */
	fun children(packageName: String): List<ModuleClasspathLookup.Child>

	/** Returns whether a top-level class of the classpath is in the package [name] or a subpackage. */
	fun isPackage(name: String): Boolean

	/** Returns whether [qualifiedName] names a top-level class of the classpath. */
	fun isClass(qualifiedName: String): Boolean
}

/**
 * Builds the lookup for [module] from the indexes currently registered for its project: its compile
 * classpath, and the Kotlin sources it compiles, which the classpath holds only after a build.
 */
internal fun classpathLookupOf(module: ModuleProject): ClasspathLookup {
	val registry = ProjectManagerImpl.getInstance().indexingServiceManager.registry
	val lookup = ModuleClasspathLookup.of(module, registry)
	val classpath =
		object : ClasspathLookup {
			override fun children(packageName: String) = lookup.children(packageName)

			override fun isPackage(name: String) = lookup.isPackage(name)

			override fun isClass(qualifiedName: String) = lookup.isClass(qualifiedName)
		}
	val kotlinIndex = registry.get(KT_SOURCE_FILE_INDEX_KEY) ?: return classpath
	return CombinedLookup(listOf(classpath, KotlinSourceLookup(kotlinIndex, module::getCompileSourceDirectories)))
}

/** The packages and classes of the Kotlin files under [sourceDirs], read from the Kotlin source [index]. */
internal class KotlinSourceLookup(
	private val index: JvmSymbolIndex,
	sourceDirs: () -> Collection<File>,
) : ClasspathLookup {
	// The index holds the files of every module, and those of tests.
	private val files by lazy {
		val roots = sourceDirs().map { it.toPath() }
		index.activeSources().filter { file -> Paths.get(file).let { path -> roots.any(path::startsWith) } }
	}

	/** Only plain classes: a view is never an interface, an object or the class of a file's functions. */
	override fun children(packageName: String): List<ModuleClasspathLookup.Child> =
		index.subpackages(packageName, files).map {
			ModuleClasspathLookup.Child(it.substringAfterLast('.'), it, isClass = false)
		} +
			index
				.findTopLevelClassesInPackage(packageName, files)
				.filter { it.kind == JvmSymbolKind.CLASS }
				.map { ModuleClasspathLookup.Child(it.shortName, it.fqName, isClass = true) }

	override fun isPackage(name: String): Boolean = index.containsPackage(name, files)

	override fun isClass(qualifiedName: String): Boolean =
		index.containsTopLevelClass(
			packageName = qualifiedName.substringBeforeLast('.', missingDelimiterValue = ""),
			simpleName = qualifiedName.substringAfterLast('.'),
			sourceIds = files,
		)
}

/** Answers from all of [lookups]. The same name can come from more than one of them. */
internal class CombinedLookup(
	private val lookups: List<ClasspathLookup>,
) : ClasspathLookup {
	override fun children(packageName: String) = lookups.flatMap { it.children(packageName) }

	override fun isPackage(name: String) = lookups.any { it.isPackage(name) }

	override fun isClass(qualifiedName: String) = lookups.any { it.isClass(qualifiedName) }
}
