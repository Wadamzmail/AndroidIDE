package dev.mutwakil.androidide.git

/** Adds [watermark] at the end of a commit message, unless it is in it. */
internal fun withWatermark(
	message: String,
	watermark: String?,
): String {
	val text = message.trim()
	val line = watermark?.trim().orEmpty()
	return if (line.isEmpty() || text.contains(line, ignoreCase = true)) text else "$text\n\n$line"
}
