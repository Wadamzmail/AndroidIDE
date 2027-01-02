package dev.mutwakil.androidide.git.ui

import java.io.File

/** What the git tool window needs of the editor that it is in. */
interface GitHost {
	/** The file in the current tab of the editor. */
	val currentFile: File?

	/** The text that commits get if the preferences allow it, or null if they do not. */
	val watermark: String?

	fun openFile(file: File)

	fun openGitPreferences()

	fun copy(text: String)

	fun clearCredentials()
}
