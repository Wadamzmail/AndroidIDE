package dev.mutwakil.androidide.git.core

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import java.io.File

/**
 * What else belongs to a commit that stopped with conflicts when it was picked or reverted: those still to be done
 * after it, and where the branch was before the first one. JGit only knows the one that stopped. It is in a file, as
 * the app can be closed meanwhile.
 */
internal class GitSequence(
	private val repository: Repository,
) {
	enum class Kind { PICK, REVERT }

	class Entry(
		val kind: Kind,
		/** The last commit before the first one was applied. */
		val start: ObjectId,
		/** The last commit when [stopped] could not be applied. */
		val head: ObjectId,
		val stopped: ObjectId,
		val waiting: List<ObjectId>,
	)

	private val file: File
		get() = File(repository.directory, "ANDROIDIDE_SEQUENCE")

	fun write(entry: Entry) {
		if (entry.waiting.isEmpty() && entry.start == entry.head) return clear()
		writeWhole(file, (listOf(entry.kind.name) + (listOf(entry.start, entry.head, entry.stopped) + entry.waiting).map { it.name }).joinToString("\n"))
	}

	private fun read(): Entry? {
		val lines = readLinesOrNull(file) ?: return null
		val kind = Kind.entries.firstOrNull { it.name == lines.firstOrNull() }
		val ids = lines.drop(1)
		// What cannot be understood must not keep the repository from being used, or reset
		if (kind == null || ids.size < 3 || !ids.all(ObjectId::isId)) return null
		val (start, head, stopped) = ids.map(ObjectId::fromString)
		return Entry(kind, start, head, stopped, ids.drop(3).map(ObjectId::fromString))
	}

	/** What belongs to the commit that is stopped now, or null if nothing does. */
	fun ofStopped(): Entry? = read()?.takeIf { it.stopped == stoppedNow(it.kind) && it.head == repository.resolve(Constants.HEAD) }

	private fun stoppedNow(kind: Kind): ObjectId? = if (kind == Kind.PICK) repository.readCherryPickHead() else repository.readRevertHead()

	/** Forgets what belongs to one that was ended elsewhere, as in the terminal, if it can be told by now. */
	fun forgetEnded() {
		val entry = read() ?: return
		val stopped = stoppedNow(entry.kind)
		if (if (stopped == null) entry.head == repository.resolve(Constants.HEAD) else stopped != entry.stopped) clear()
	}

	/**
	 * What waits for the commit that was made last. Null if nothing does, or if the operation was ended elsewhere,
	 * as in the terminal, so that the last commit has nothing to do with it.
	 */
	fun afterCommit(): Entry? {
		val entry = read()?.takeIf { it.waiting.isNotEmpty() } ?: return null
		val last = repository.resolve(Constants.HEAD) ?: return null
		val isNext =
			RevWalk(repository).use { walk ->
				val commit = walk.parseCommit(last)
				// A picked commit keeps its author and the time. Nothing tells a reverted one for sure
				commit.parents.any { it == entry.head } &&
					(entry.kind == Kind.REVERT || commit.authorIdent == walk.parseCommit(entry.stopped).authorIdent)
			}
		return entry.takeIf { isNext }
	}

	fun clear() {
		file.delete()
	}
}
