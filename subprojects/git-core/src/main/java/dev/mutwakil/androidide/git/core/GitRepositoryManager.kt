package dev.mutwakil.androidide.git.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.transport.CredentialsProvider
import java.io.File
import java.io.IOException

/**
 * Utility class for detecting and opening Git repositories.
 */
object GitRepositoryManager {
	/** The directory with the data of the repository that [dir] is in, or null if it is in none. */
	suspend fun gitDirOf(dir: File): File? =
		withContext(Dispatchers.IO) {
			FileRepositoryBuilder().readEnvironment().findGitDir(dir).gitDir
		}

	/**
	 * Opens the repository that [dir] is in, or returns null if it is in none.
	 *
	 * @throws IOException If there is one that cannot be opened.
	 */
	suspend fun openRepository(dir: File): GitRepository? =
		withContext(Dispatchers.IO) {
			if (gitDirOf(dir) != null) return@withContext JGitRepository(dir)
			// JGit skips those that it cannot read. Git takes an empty directory for none too
			generateSequence(dir.canonicalFile) { it.parentFile }
				.map { File(it, Constants.DOT_GIT) }
				.firstOrNull { it.isFile || (it.isDirectory && it.list()?.isEmpty() != true) }
				?.let { throw IOException("$it is there, but is not a valid repository") }
			null
		}

	/**
	 * Clones a Git repository from the given URL to the specified directory.
	 *
	 * @param url The URL of the repository to clone.
	 * @param destDir The destination directory.
	 * @param credentialsProvider Optional credentials provider for authentication.
	 * @return The cloned [GitRepository].
	 */
	suspend fun cloneRepository(
		url: String,
		destDir: File,
		credentialsProvider: CredentialsProvider? = null,
		progressMonitor: ProgressMonitor? = null,
	): GitRepository =
		withContext(Dispatchers.IO) {
			val cloneCommand =
				Git
					.cloneRepository()
					.setURI(url)
					.setDirectory(destDir)
					.setCloneAllBranches(true)

			if (progressMonitor != null) {
				cloneCommand.setProgressMonitor(progressMonitor)
			}

			if (credentialsProvider != null) {
				cloneCommand.setCredentialsProvider(credentialsProvider)
			}

			try {
				cloneCommand.call().close()
				JGitRepository(destDir)
			} catch (e: Exception) {
				throw e
			}
		}

	/**
	 * Initializes a new Git repository at the specified directory, and then returns a new
	 * [JGitRepository]
	 */
	suspend fun initRepository(dir: File): GitRepository =
		withContext(Dispatchers.IO) {
			Git
				.init()
				.setDirectory(dir)
				.call()
				.close()
			JGitRepository(dir)
		}
}