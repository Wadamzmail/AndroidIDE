package dev.mutwakil.androidide.git.core

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import java.io.File

/**
 * The commits still to be picked or reverted after one that stopped with conflicts. JGit only knows the one that
 * stopped. They are in a file, as the app can be closed meanwhile.
 */
internal class GitSequence(
	private val repository: Repository,
) {
	enum class Kind { PICK, REVERT }

	class Entry(
		val kind: Kind,
		val waiting: List<ObjectId>,
	)

	private val file: File
		get() = File(repository.directory, "ANDROIDIDE_SEQUENCE")

	/** [head] is the last commit, on which [stopped] could not be applied. */
	fun write(
		kind: Kind,
		head: ObjectId,
		stopped: ObjectId,
		waiting: List<ObjectId>,
	) {
		if (waiting.isEmpty()) return clear()
		file.writeText((listOf(kind.name, head.name, stopped.name) + waiting.map { it.name }).joinToString("\n"))
	}

	/**
	 * What waits for the commit that was made last. Null if nothing does, or if the operation was ended elsewhere,
	 * as in the terminal, so that the last commit has nothing to do with it.
	 */
	fun afterCommit(): Entry? {
		if (!file.exists()) return null
		val lines = file.readLines()
		val kind = Kind.entries.firstOrNull { it.name == lines.firstOrNull() }
		if (kind == null || lines.size < 4) return null
		val last = repository.resolve(Constants.HEAD) ?: return null
		val isNext = RevWalk(repository).use { walk -> walk.parseCommit(last).parents.any { it.name == lines[1] } }
		return if (isNext) Entry(kind, lines.drop(3).map(ObjectId::fromString)) else null
	}

	fun clear() {
		file.delete()
	}
}
