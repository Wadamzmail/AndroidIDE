package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.Closeable
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/**
 * Interface defining core Git repository operations.
 */
interface GitRepository : Closeable {
	val rootDir: File

	// The `.git` metadata directory for this repository.
	val gitDir: File
		get() = File(rootDir, ".git")

	val history: GitHistory

	val stashes: GitStashes

	val branches: GitBranches

	val workTree: GitWorkTree

	val integration: GitIntegration

	val remotes: GitRemotes

	/**
	 * Creates a [GitRepositoryWatcher] bound to this repository's [gitDir].
	 */
	fun createWatcher(
		scope: CoroutineScope,
		debounceDelay: Duration = GitRepositoryWatcher.DEFAULT_DEBOUNCE_DELAY,
		context: CoroutineContext = Dispatchers.Main.immediate,
		onGitStateChanged: suspend () -> Unit,
	): GitRepositoryWatcher =
		GitRepositoryWatcher(
			gitDir = gitDir,
			scope = scope,
			debounceDelay = debounceDelay,
			context = context,
			onGitStateChanged = onGitStateChanged,
		)

	suspend fun getStatus(): GitStatus

	/**
	 * Renames a tracked file or directory in Git's index cache.
	 *
	 * Evicts any entries matching [oldFile] (including case-insensitive variants or duplicate index entries)
	 * and stages the newly renamed [newFile] in the index.
	 *
	 * @param oldFile The original file or directory.
	 * @param newFile The new file or directory after rename.
	 * @return `true` if any tracked index entries were renamed, `false` otherwise.
	 */
	suspend fun renamePath(
		oldFile: File,
		newFile: File,
	): Boolean

	// Git commit watermark configurations
	suspend fun isCommitWatermarkEnabled(): Boolean

	suspend fun setCommitWatermarkEnabled(enabled: Boolean)
}
