package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.indexing.jvm.JvmClassInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.JvmVisibility
import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.compiler.read
import dev.mutwakil.androidide.lsp.kotlin.utils.toVirtualFileOrNull
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.utils.ClassTrie
import dev.mutwakil.androidide.utils.SourceClassTrie
import dev.mutwakil.androidide.utils.SourceClassTrie.SourceNode
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.com.intellij.psi.PsiJavaFile
import org.jetbrains.kotlin.com.intellij.psi.PsiModifier
import org.jetbrains.kotlin.name.Name
import java.nio.file.Path
import kotlin.io.path.pathString

/**
 * Java files read for one request by prefix. Each is parsed to learn its class's kind and visibility, so this
 * bounds what a one-letter prefix costs in a large project.
 */
internal const val JAVA_SOURCE_CLASS_LIMIT = 50

/**
 * The top-level Java source classes a Kotlin file can see: its module's and its dependencies'.
 *
 * The symbol indexes hold Kotlin sources and class files only. Java sources are tracked by the project
 * model, which follows file events, so they are looked up there instead of being indexed twice.
 *
 * Only the class a file is named after is known, not nested ones: finding those would mean reading
 * every file. Every function that returns symbols reads files, so never call one on the main thread.
 */
internal class JavaSourceClasses(
	private val env: AbstractCompilationEnvironment,
	private val classes: SourceClassTrie,
) {
	/** The class whose simple name is [name], one per package that has it. Not limited: the user must see every choice. */
	fun named(name: String): Sequence<JvmSymbol> = symbols(sources(classes.root) { it.name == name }, limit = Int.MAX_VALUE)

	/** The classes whose simple name starts with [prefix], ignoring case, by name. */
	fun startingWith(prefix: String): Sequence<JvmSymbol> =
		symbols(sources(classes.root) { it.name.startsWith(prefix, ignoreCase = true) }.sortedBy { it.name })

	/** The classes of [packageName] itself whose simple name starts with [prefix], ignoring case. */
	fun inPackage(
		packageName: String,
		prefix: String,
	): Sequence<JvmSymbol> =
		symbols(
			childrenOf(packageName)
				.asSequence()
				.filterIsInstance<SourceNode>()
				.filter { it.name.startsWith(prefix, ignoreCase = true) }
				.sortedBy { it.name },
		)

	/**
	 * The simple names of the direct subpackages of [packageName] that hold a class [isVisible] accepts, at any
	 * depth. Reads at most [JAVA_SOURCE_CLASS_LIMIT] files in all; a package it could not finish is kept.
	 */
	fun subpackages(
		packageName: String,
		prefix: String,
		isVisible: (JvmSymbol) -> Boolean,
	): List<String> {
		var filesLeft = JAVA_SOURCE_CLASS_LIMIT
		return childrenOf(packageName)
			.filter { it !is SourceNode && it.name.startsWith(prefix, ignoreCase = true) }
			.filter { subpackage ->
				sources(subpackage) { true }.any { source ->
					abortIfCancelled()
					filesLeft-- <= 0 || symbolOf(source)?.let(isVisible) == true
				}
			}.map { it.name }
	}

	private fun childrenOf(packageName: String): List<ClassTrie.Node> {
		val node = if (packageName.isEmpty()) classes.root else classes.findNode(packageName)
		return node
			?.children
			?.values
			?.toList()
			.orEmpty()
	}

	private fun sources(
		root: ClassTrie.Node,
		filter: (SourceNode) -> Boolean,
	): Sequence<SourceNode> =
		sequence {
			val pending = ArrayDeque(listOf(root))
			while (pending.isNotEmpty()) {
				val node = pending.removeLast()
				if (node is SourceNode && filter(node)) yield(node)
				pending.addAll(node.children.values)
			}
		}

	private fun symbols(
		sources: Sequence<SourceNode>,
		limit: Int = JAVA_SOURCE_CLASS_LIMIT,
	): Sequence<JvmSymbol> =
		sources
			// A class in the default package cannot be imported.
			.filter { it.packageName.isNotEmpty() && Name.isValidIdentifier(it.name) }
			.take(limit)
			.mapNotNull {
				abortIfCancelled()
				symbolOf(it)
			}

	private fun symbolOf(source: SourceNode): JvmSymbol? =
		env.project.read {
			val file = source.file.toVirtualFileOrNull()?.let(env.psiManager::findFile) as? PsiJavaFile
			val cls = file?.classes?.firstOrNull { it.name == source.name } ?: return@read null
			val internalName = "${source.packageName.replace('.', '/')}/${source.name}"
			JvmSymbol(
				key = internalName,
				sourceId = source.file.pathString,
				name = internalName,
				shortName = source.name,
				packageName = source.packageName,
				kind = cls.symbolKind(),
				language = JvmSourceLanguage.JAVA,
				visibility = if (cls.hasModifierProperty(PsiModifier.PUBLIC)) JvmVisibility.PUBLIC else JvmVisibility.PACKAGE_PRIVATE,
				isDeprecated = cls.isDeprecated,
				data = JvmClassInfo(internalName = internalName),
			)
		}

	private fun PsiClass.symbolKind(): JvmSymbolKind =
		when {
			isAnnotationType -> JvmSymbolKind.ANNOTATION_CLASS
			isInterface -> JvmSymbolKind.INTERFACE
			isEnum -> JvmSymbolKind.ENUM
			else -> JvmSymbolKind.CLASS
		}

	companion object {
		/** The Java classes [file] can see, or null when it belongs to no module of the open project. */
		fun visibleFrom(
			env: AbstractCompilationEnvironment,
			file: Path,
		): JavaSourceClasses? {
			val module = IProjectManager.getInstance().findModuleForFile(file, false) ?: return null
			val scope = module.artifactScopeOf(file) ?: return null
			return JavaSourceClasses(env, module.javaSourceClasses(scope))
		}
	}
}
