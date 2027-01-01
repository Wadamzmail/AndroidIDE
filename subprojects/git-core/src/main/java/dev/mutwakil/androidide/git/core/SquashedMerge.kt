package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitResult
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import java.io.File

/**
 * A squashed merge that stopped with conflicts. Git writes down nothing of one, as the commit after it has one
 * parent like any other, so neither git nor JGit can tell that it is not finished.
 */
internal class SquashedMerge(
	private val repository: Repository,
) {
	private val file: File
		get() = File(repository.directory, "ANDROIDIDE_SQUASH")

	/** Runs the merge of [merged] in [block], and remembers it if it stops. Nothing is remembered if [merged] is null. */
	inline fun during(
		merged: ObjectId?,
		block: () -> GitResult,
	): GitResult {
		clear()
		if (merged != null) repository.resolve(Constants.HEAD)?.let { write(it, merged) }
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
	) = file.writeText("${head.name}\n${merged.name}\n")

	/** The commit that is being merged, or null if none is, or if another commit was made since. */
	fun merged(): ObjectId? {
		if (!file.exists()) return null
		val lines = file.readLines()
		if (lines.size < 2 || repository.resolve(Constants.HEAD)?.name != lines[0]) return null
		return ObjectId.fromString(lines[1])
	}

	fun clear() {
		file.delete()
	}
}
