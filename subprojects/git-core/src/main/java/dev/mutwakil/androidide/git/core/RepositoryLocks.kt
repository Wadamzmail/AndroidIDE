package dev.mutwakil.androidide.git.core

import kotlinx.coroutines.sync.Mutex
import org.eclipse.jgit.lib.Repository
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What must not run at the same time in a repository. */
internal class RepositoryLocks private constructor() {
	/** Held from finding a stash to dropping it, as another one in between would change the numbers. */
	val stashes = Any()

	/**
	 * Held during operations that check something out, until the changes stashed for them are restored, and while
	 * a patch is applied, as that can put the files back. So whatever else changes files on disk holds it too.
	 */
	val operations = Mutex()

	/** Held from reading the config to saving it, or to taking a change back that could not be saved. */
	val config = Any()

	companion object {
		/** By the directory of the repository, as it can be open more than once. */
		private val LOCKS = ConcurrentHashMap<File, RepositoryLocks>()

		fun of(repository: Repository): RepositoryLocks = LOCKS.getOrPut(repository.directory.canonicalFile) { RepositoryLocks() }
	}
}
