package dev.mutwakil.androidide.shortcuts

import java.io.File
import java.io.IOException

/**
 * What a reload of the user keymap file found.
 *
 * @property problems Everything rejected in the file; empty when it loaded cleanly or is absent.
 */
data class KeymapLoadReport(
	val problems: List<KeymapProblem>,
)

/**
 * Holds the keymap in effect: the defaults, plus the user's keymap file when there is one.
 *
 * @param userFileProvider Supplies the user keymap file, or null while the IDE home directory is not
 * known yet. The file itself may not exist.
 * @param defaults The built-in bindings, the lowest layer.
 * @param parser Reads the contents of [userFile] into the top layer.
 */
class KeymapStore(
	private val userFileProvider: () -> File?,
	private val defaults: KeymapLayer,
	private val parser: KeymapFileParser,
) {
	/** The keymap to dispatch with. Starts as the defaults alone until [reloadIfChanged] runs. */
	@Volatile
	var keymap: Keymap = Keymap.compose(listOf(defaults))
		private set

	/** The user keymap file, or null until the IDE home directory is known. */
	fun userFile(): File? = userFileProvider()

	// Null until the first load, and again after a failed read so the next reload retries.
	private var loaded: UserKeymapContent? = null

	// The last report with problems, until the user was told of them.
	private var unshown: KeymapLoadReport? = null

	/**
	 * Re-reads [userFile] and rebuilds the keymap when its content differs from the last load; the
	 * first call always loads. Content, not modified time, decides: an edit can keep both the time
	 * and the length. Does disk I/O on the calling thread, so keep it off the main thread.
	 *
	 * @return The report of the reload, or null when the content is unchanged or the file's location
	 * is not known yet. Problems are reported again until [markShown] is called with their report.
	 */
	@Synchronized
	fun reloadIfChanged(): KeymapLoadReport? {
		val userFile = userFileProvider() ?: return null
		val report = load(userFile) ?: return unshown
		unshown = report.takeIf { it.problems.isNotEmpty() }
		return report
	}

	private fun load(userFile: File): KeymapLoadReport? {
		val current =
			try {
				if (userFile.exists()) UserKeymapContent.Present(userFile.readText()) else UserKeymapContent.Absent
			} catch (e: IOException) {
				loaded = null
				keymap = Keymap.compose(listOf(defaults))
				return KeymapLoadReport(listOf(KeymapProblem(null, "cannot read ${userFile.name}: ${e.message}")))
			}
		if (current == loaded) return null

		val report =
			when (current) {
				UserKeymapContent.Absent -> {
					keymap = Keymap.compose(listOf(defaults))
					KeymapLoadReport(emptyList())
				}

				is UserKeymapContent.Present -> {
					val result = parser.parse(current.text, "user")
					keymap = Keymap.compose(listOf(defaults, result.layer))
					KeymapLoadReport(result.problems)
				}
			}
		// Last, so that a load that throws is tried again.
		loaded = current
		return report
	}

	/** Ends the repetition of [report], after the user has seen it. A newer report is still pending. */
	@Synchronized
	fun markShown(report: KeymapLoadReport) {
		if (unshown === report) unshown = null
	}
}

/** What the user keymap file held when it was read. */
private sealed interface UserKeymapContent {
	/** The file did not exist. */
	data object Absent : UserKeymapContent

	/** The file existed with [text]. */
	data class Present(
		val text: String,
	) : UserKeymapContent
}
