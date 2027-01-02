package dev.mutwakil.androidide.git.core

import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.asContextElement
import org.eclipse.jgit.lib.Config
import org.eclipse.jgit.lib.DefaultTypedConfigGetter
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.util.FS
import java.io.File

/**
 * The git config outside of repositories: that which the bundled native git reads, and what JGit makes of it.
 */
object GitSystemConfig {
	private val isUnsigned = ThreadLocal<Boolean>()

	/**
	 * In a coroutine with this, JGit ignores that a git config asks for signed commits. It has nothing to sign
	 * with here, and refuses every commit if the config names a format that it does not know, as `ssh`. Only the
	 * operations of [GitComponent] have it. No file is changed, so git in the terminal still signs.
	 */
	internal fun unsigned(): ThreadContextElement<Boolean> = isUnsigned.asContextElement(true)

	/** Whether commits in [repository] should be signed, as the user or the repository wants it. */
	internal fun asksForSignature(repository: Repository): Boolean = isSet(repository, "commit", "gpgsign")

	/** The same for tags with a message. */
	internal fun asksForSignedTags(repository: Repository): Boolean =
		isSet(repository, "tag", "gpgsign") || isSet(repository, "tag", "forceSignAnnotated")

	private fun isSet(
		repository: Repository,
		section: String,
		name: String,
	): Boolean = DefaultTypedConfigGetter().getBoolean(repository.config, section, null, name, false)

	init {
		Config.setTypedConfigGetter(UnsignedConfigGetter)
	}

	private object UnsignedConfigGetter : DefaultTypedConfigGetter() {
		override fun getBoolean(
			config: Config,
			section: String,
			subsection: String?,
			name: String,
			defaultValue: Boolean,
		): Boolean {
			val isSigning = name.equals("gpgsign", ignoreCase = true) || name.equals("forceSignAnnotated", ignoreCase = true)
			return if (isSigning && isUnsigned.get() == true) false else super.getBoolean(config, section, subsection, name, defaultValue)
		}

		override fun <T : Enum<*>> getEnum(
			config: Config,
			all: Array<T>?,
			section: String,
			subsection: String?,
			name: String,
			defaultValue: T?,
		): T? = if (section == "gpg" && isUnsigned.get() == true) defaultValue else super.getEnum(config, all, section, subsection, name, defaultValue)
	}

	/**
	 * Adds a `safe.directory` entry to [configFile] that lets git work in every repository under
	 * [directory], whoever owns it, unless the entry is already there. Every other entry is kept.
	 *
	 * The entry is the directory's path followed by a slash and an asterisk, a form git reads from 2.46 on.
	 */
	fun trustRepositoriesUnder(
		configFile: File,
		directory: File,
	) {
		val entry = directory.absolutePath + "/*"
		val config = FileBasedConfig(configFile, FS.DETECTED)
		config.load()
		val directories = config.getStringList("safe", null, "directory").toList()
		if (entry in directories) {
			return
		}
		config.setStringList("safe", null, "directory", directories + entry)
		config.save()
	}
}
