package dev.mutwakil.androidide.git.core.models

/**
 * Represents a Git branch.
 */
data class GitBranch(
	val name: String,
	val fullName: String,
	val isCurrent: Boolean,
	val isRemote: Boolean,
	val remoteName: String? = null,
	/** The short name of the remote branch that this one tracks, or null if it tracks none that exists. */
	val upstream: String? = null,
	/** Commits that the upstream does not have. */
	val ahead: Int = 0,
	/** Commits of the upstream that this branch does not have. */
	val behind: Int = 0,
) {
	/** The [name], or the [fullName] if the short one can be taken for that of something else, as `refs/tags/name`. */
	val revision: String
		get() = if (name.startsWith("refs/")) fullName else name

	/** The name without that of the remote. */
	val localName: String
		get() = if (remoteName == null) name else name.removePrefix("$remoteName/")
}
