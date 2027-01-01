package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitResult
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import java.io.File
import java.io.FileNotFoundException

/**
 * A squashed merge that stopped with conflicts. Git writes down nothing of one, as the commit after it has one
 * parent like any other, so neither git nor JGit can tell that it is not finished.
 */
internal class SquashedMerge(
	private val repository: Repository,
) {
	private val file: File
		get() = File(repository.directory, "ANDROIDIDE_SQUASH")

	private val log: File
		get() = File(repository.directory, "logs/HEAD")

	/** Runs the merge of [merged] in [block], and remembers it if it stops. Nothing is remembered if [merged] is null. */
	inline fun during(
		merged: ObjectId?,
		block: () -> GitResult,
	): GitResult {
		clear()
		if (merged != null) {
			// Git goes on with a log that is there, also if it is told not to make any
			log.parentFile?.mkdirs()
			log.createNewFile()
			repository.resolve(Constants.HEAD)?.let { write(it, merged) }
		}
		var result: GitResult? = null
		try {
			result = block()
			return result
		} finally {
			if (result !is GitResult.Conflicts) clear()
		}
	}

	fun write(
		head: ObjectId,
		merged: ObjectId,
	) = file.writeText("${head.name}\n${merged.name}\n${lastMove()}\n")

	/** The last line of the log of HEAD. Git also writes one for a reset to the same commit, which ends the merge. */
	private fun lastMove(): String =
		repository
			.getReflogReader(Constants.HEAD)
			?.lastEntry
			?.run { "${newId.name} ${who.toExternalString()} $comment" }
			.orEmpty()

	/** Whether a merge is written down, also if it ended since. */
	val isKnown: Boolean
		get() = file.exists()

	/** The commit that is being merged, or null if none is, or if there was a commit or a reset since. */
	fun merged(): ObjectId? {
		// It can be cleared at any time
		val lines = readLinesOrNull(file) ?: return null
		if (lines.size < 3 || repository.resolve(Constants.HEAD)?.name != lines[0]) return null
		val move = lastMove()
		// The log can be emptied meanwhile, which ends nothing. But a reset can be lost with it, which leaves no conflicts
		val isLive = move == lines[2] || (move.isEmpty() && repository.readDirCache().hasUnmergedPaths())
		return if (isLive) ObjectId.fromString(lines[1]) else null
	}

	fun clear() {
		if (file.delete() && log.length() == 0L) log.delete()
	}
}

/** The lines of a [file], or null if it is not there. */
internal fun readLinesOrNull(file: File): List<String>? =
	try {
		file.readLines()
	} catch (_: FileNotFoundException) {
		null
	}
