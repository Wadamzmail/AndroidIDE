package dev.mutwakil.androidide.git.core

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.StoredConfig
import java.io.File

/** Changes the config and saves it, in one step for others that do it with this. */
internal fun Repository.changeConfig(change: StoredConfig.() -> Unit) =
	withConfigRestored {
		config.change()
		config.save()
	}

/**
 * Runs [block], which saves the config itself, as the commands of JGit do. If it fails, what is in the memory is as it
 * is on disk, so that nothing is shown or saved later that was not saved.
 */
internal fun <T> Repository.withConfigRestored(block: () -> T): T =
	synchronized(RepositoryLocks.of(this).config) {
		config.load()
		try {
			block()
		} catch (e: Throwable) {
			// Loading it would keep what is in the memory, as the file is the same as the last time
			runCatching { config.fromText(readLinesOrNull(File(directory, Constants.CONFIG)).orEmpty().joinToString("\n")) }.onFailure(e::addSuppressed)
			throw e
		}
	}
