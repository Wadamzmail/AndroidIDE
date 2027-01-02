package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitResult
import org.eclipse.jgit.internal.storage.file.LockFile
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.util.RawParseUtils
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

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
			repository.resolve(Constants.HEAD)?.let { head ->
				// An empty log could not be told from one that was emptied after a reset. Git goes on with a log that
				// is there, also if it is told not to make any
				if (!beginLog { merged }) write(head, merged, lastMove())
			}
		}
		var result: GitResult? = null
		try {
			result = block()
			return result
		} finally {
			if (result !is GitResult.Conflicts) clear()
		}
	}

	/**
	 * Writes the first line of the log of HEAD, and the merge of what [merged] returns as going on from there. Does
	 * nothing and returns false if there is a log, if nothing is merged, or while another git moves HEAD.
	 */
	fun beginLog(merged: () -> ObjectId?): Boolean {
		// Git holds this while it writes to the log, also for a reset to the same commit
		val lock = LockFile(File(repository.directory, Constants.HEAD))
		if (!lock.lock()) return false
		try {
			if (log.length() != 0L) return false
			val commit = merged() ?: return false
			val head = repository.resolve(Constants.HEAD) ?: return false
			// As it is read again
			val who = RawParseUtils.parsePersonIdent(PersonIdent(repository).toExternalString())
			// This one first. If the log cannot be written the merge still goes on as with an empty one
			write(head, commit, moveOf(head, who, FIRST_MOVE))
			log.parentFile?.mkdirs()
			writeWhole(log, "${head.name} ${head.name} ${who.toExternalString()}\t$FIRST_MOVE\n")
			return true
		} finally {
			lock.unlock()
		}
	}

	fun write(
		head: ObjectId,
		merged: ObjectId,
		move: String,
	) = writeWhole(file, "${head.name}\n${merged.name}\n$move\n")

	/**
	 * Begins the log of HEAD again if it was emptied during a merge. To be called before conflicts are resolved, as
	 * without the log only they tell that the merge goes on.
	 */
	fun keepLive() {
		if (isKnown && lastMove().isEmpty()) beginLog(::merged)
	}

	/** The last line of the log of HEAD. Git also writes one for a reset to the same commit, which ends the merge. */
	private fun lastMove(): String =
		repository
			.getReflogReader(Constants.HEAD)
			?.lastEntry
			?.run { moveOf(newId, who, comment) }
			.orEmpty()

	private fun moveOf(
		commit: ObjectId,
		who: PersonIdent,
		comment: String,
	) = "${commit.name} ${who.toExternalString()} $comment"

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
		val isLive = if (move.isEmpty()) repository.readDirCache().hasUnmergedPaths() else move == lines[2]
		return if (isLive && ObjectId.isId(lines[1])) ObjectId.fromString(lines[1]) else null
	}

	fun clear() {
		if (file.delete() && log.length() in 1..MAX_FIRST_MOVE && log.readText().run { endsWith("\t$FIRST_MOVE\n") && count { it == '\n' } == 1 }) log.delete()
	}

	private companion object {
		const val FIRST_MOVE = "merge --squash: begun"
		const val MAX_FIRST_MOVE = 4096
	}
}

/** Replaces a [file] in one step, so that it never has only a part of [text], also if the app is stopped. */
internal fun writeWhole(
	file: File,
	text: String,
) {
	val new = Files.createTempFile(file.absoluteFile.parentFile.toPath(), file.name, null)
	try {
		FileOutputStream(new.toFile()).use { out ->
			out.write(text.toByteArray())
			out.fd.sync()
		}
		Files.move(new, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
	} finally {
		Files.deleteIfExists(new)
	}
}

/** The lines of a [file], or null if it is not there. It is not taken for missing if it only cannot be read. */
internal fun readLinesOrNull(file: File): List<String>? =
	try {
		Files.readAllBytes(file.toPath()).decodeToString().reader().readLines()
	} catch (_: NoSuchFileException) {
		null
	}
