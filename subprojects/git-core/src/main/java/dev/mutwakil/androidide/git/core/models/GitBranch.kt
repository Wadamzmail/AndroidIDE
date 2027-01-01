package dev.mutwakil.androidide.git.core.models

import org.eclipse.jgit.lib.ObjectId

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
	/** What git takes for this branch only. Another branch can be called like one of a remote, or like a commit. */
	val revision: String
		get() = if (isRemote || name.startsWith("refs/") || ObjectId.isId(name)) fullName else name

	/** The name without that of the remote. */
	val localName: String
		get() = if (remoteName == null) name else name.removePrefix("$remoteName/")
}
