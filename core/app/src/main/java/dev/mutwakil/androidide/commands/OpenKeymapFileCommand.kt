package dev.mutwakil.androidide.commands

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

/**
 * Opens the user keymap file in the editor, first creating it with no bindings if it is missing.
 *
 * @property title Human-readable name.
 * @param keymapFile Supplies the keymap file, or null while its location is not known yet.
 * @param scope Runs the file creation; it must outlive the screen that triggered the command.
 */
class OpenKeymapFileCommand(
	override val title: String,
	private val keymapFile: () -> File?,
	private val scope: CoroutineScope,
) : Command {
	override val id: String
		get() = ID

	override fun isEnabled(
		context: CommandContext,
		arguments: CommandArguments,
	): Boolean = keymapFile() != null && context.capability<EditorFileOpener>() != null

	override fun run(
		context: CommandContext,
		arguments: CommandArguments,
	) {
		val file = keymapFile() ?: return
		val opener = context.capability<EditorFileOpener>() ?: return
		scope.launch {
			val exists = withContext(Dispatchers.IO) { createIfMissing(file) }
			if (exists) {
				withContext(Dispatchers.Main) { opener.open(file) }
			}
		}
	}

	private fun createIfMissing(file: File): Boolean =
		// One at a time, as the check for an existing file and the move are two steps.
		synchronized(OpenKeymapFileCommand::class.java) {
			if (file.exists()) return true
			var draft: File? = null
			try {
				file.parentFile?.mkdirs()
				// The keymap appears with its whole content, as half a file would be taken for the user's own.
				draft = File.createTempFile(file.name, ".tmp", file.absoluteFile.parentFile)
				draft.writeText(EMPTY_KEYMAP)
				// Without REPLACE_EXISTING, a file saved in between is kept.
				Files.move(draft.toPath(), file.toPath())
				true
			} catch (e: FileAlreadyExistsException) {
				true
			} catch (e: IOException) {
				log.error("Cannot create keymap file {}", file, e)
				false
			} finally {
				draft?.delete()
			}
		}

	/** Command ID. */
	companion object {
		/** ID that key bindings refer to. */
		const val ID = "ide.command.keymap.openFile"

		private const val EMPTY_KEYMAP = """{"version": 1, "bindings": []}"""

		private val log = LoggerFactory.getLogger(OpenKeymapFileCommand::class.java)
	}
}
