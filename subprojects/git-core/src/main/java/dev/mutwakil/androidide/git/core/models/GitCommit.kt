package dev.mutwakil.androidide.git.core.models

/**
 * Represents a Git commit.
 */
data class GitCommit(
	val hash: String,
	val shortHash: String,
	val authorName: String,
	val authorEmail: String,
	val message: String,
	val timestamp: Long,
	val parentHashes: List<String>,
	val hasBeenPushed: Boolean,
) {
	/** The first line of the message. */
	val subject: String
		get() = message.lineSequence().first()

	val isMerge: Boolean
		get() = parentHashes.size > 1
}
