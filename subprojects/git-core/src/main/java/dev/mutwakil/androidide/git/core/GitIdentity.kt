package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitAuthor
import org.eclipse.jgit.util.SystemReader

/** Who makes the commits that JGit writes by itself, as those of merges and rebases. */
object GitIdentity {
	/** Uses [author] in every repository that does not name another one. Nothing is written to a file. */
	fun setDefault(author: GitAuthor) {
		val config = SystemReader.getInstance().userConfig
		if (config.getString("user", null, "name") != author.name) config.setString("user", null, "name", author.name)
		if (config.getString("user", null, "email") != author.email) config.setString("user", null, "email", author.email)
	}
}
