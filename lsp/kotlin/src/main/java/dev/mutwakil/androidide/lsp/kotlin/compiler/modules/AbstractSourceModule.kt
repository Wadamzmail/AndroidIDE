package dev.mutwakil.androidide.lsp.kotlin.compiler.modules

import dev.mutwakil.androidide.lsp.kotlin.compiler.index.isMissingClasspathFile
import dev.mutwakil.androidide.lsp.kotlin.compiler.read
import dev.mutwakil.androidide.lsp.kotlin.compiler.services.ProjectStructureProvider
import org.jetbrains.kotlin.com.intellij.openapi.module.Module
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.kotlin.com.intellij.openapi.vfs.VirtualFileManager
import org.jetbrains.kotlin.com.intellij.psi.search.GlobalSearchScope
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.LinkOption
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

private val logger = LoggerFactory.getLogger(AbstractSourceModule::class.java)

/**
 * The `.kt` and `.java` files under [root], not following symlinked folders. A build or a delete can
 * remove a folder while it is being walked; `Path.walk` throws there, and the indexer's scope has no
 * exception handler, so this skips what cannot be read and goes on.
 *
 * Each folder is listed only when the sequence reaches it, so a cancelled scan stops the walk.
 */
internal fun sourceFilesUnder(root: Path): Sequence<Path> =
	sequence {
		val pending = ArrayDeque(listOf(root))
		while (pending.isNotEmpty()) {
			val path = pending.removeLast()
			if (if (path == root) path.isDirectory() else path.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
				pending.addAll(childrenOf(path).asReversed())
			} else if ((path.extension == "kt" || path.extension == "java") && !path.isDirectory()) {
				// A symlink to a folder is excluded here too.
				yield(path)
			}
		}
	}

/** What [folder] holds, by name; empty when it cannot be read. */
private fun childrenOf(folder: Path): List<Path> =
	try {
		folder.listDirectoryEntries().sorted()
	} catch (error: IOException) {
		skipped(folder, error)
		emptyList()
	} catch (error: DirectoryIteratorException) {
		skipped(folder, error.cause ?: IOException(error))
		emptyList()
	}

private fun skipped(
	path: Path,
	error: IOException,
) {
	if (error.isMissingClasspathFile() || error is NotDirectoryException) {
		logger.debug("Skipping {}: it is gone", path, error)
	} else {
		logger.error("Failed to walk {}", path, error)
	}
}

internal abstract class AbstractSourceModule(
	project: Project,
	directRegularDependencies: List<KtModule>,
) : AbstractKtModule(project, directRegularDependencies) {
	override fun computeFiles(extended: Boolean): Sequence<VirtualFile> =
		contentRoots
			.asSequence()
			.flatMap { sourceFilesUnder(it) }
			.mapNotNull {
				project.read {
					VirtualFileManager.getInstance().findFileByNioPath(it)
				}
			}

	/**
	 * Membership is decided by path rather than by a frozen snapshot of
	 * [VirtualFile] instances. This keeps the content scope consistent with
	 * [ProjectStructureProvider.getModule], which resolves files to this module
	 * by path (`findModuleForSourceId`).
	 *
	 * A snapshot-based scope (`filesScope`) goes stale whenever a source file is
	 * created, or its [VirtualFile] instance changes due to a VFS refresh (e.g.
	 * right after a build). The file is then still mapped to this module by path
	 * but is absent from the scope, which makes the Analysis API reject it with
	 * `KaBaseIllegalPsiException` ("element cannot be analyzed in the context of
	 * the current session"). The predicate below mirrors the [computeFiles]
	 * filter and `findModuleForSourceId`, so the two can never disagree.
	 */
	override fun computeBaseContentScope(): GlobalSearchScope =
		object : GlobalSearchScope(project) {
			override fun contains(file: VirtualFile): Boolean {
				if (file.fileSystem.protocol != "file") return false
				val ext = file.extension
				if (ext != "kt" && ext != "java") return false
				val path = runCatching { file.toNioPath() }.getOrNull() ?: return false
				return contentRoots.any { root -> path == root || path.startsWith(root) }
			}

			override fun isSearchInModuleContent(aModule: Module): Boolean = true

			override fun isSearchInLibraries(): Boolean = false
		}
}
