package dev.mutwakil.androidide.app

import java.io.File

/** The project file operations offered to plugins, kept inside the open project. */
internal object PluginProjectFiles {
	private val RESOURCE_NAME = Regex("[A-Za-z_][A-Za-z0-9_.]*")

	/**
	 * Adds a string to the default `strings.xml` of the first module that has one (`app` first).
	 * Fails if the name is invalid or already taken.
	 */
	fun addStringResource(
		projectDir: File,
		name: String,
		value: String,
	): Boolean {
		if (!RESOURCE_NAME.matches(name)) return false
		val modules = listOf(File(projectDir, "app")) + projectDir.listFiles { file -> file.isDirectory }.orEmpty()
		val values =
			modules.map { File(it, "src/main/res/values") }.firstOrNull { File(it, "strings.xml").isFile }
				?: File(projectDir, "app/src/main/res/values").takeIf { File(projectDir, "app/src/main").isDirectory }
				?: return false
		val file = File(values, "strings.xml")
		val content =
			if (file.isFile) {
				file.readText()
			} else {
				"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n</resources>\n"
			}
		if (Regex("<string\\s[^>]*name=\"${Regex.escape(name)}\"").containsMatchIn(content)) return false

		val element = "<string name=\"$name\">${escape(value)}</string>"
		val end = content.lastIndexOf("</resources>")
		val updated =
			if (end >= 0) {
				content.substring(0, end) + "    $element\n" + content.substring(end)
			} else {
				// an empty file declares its root as <resources />
				val empty = Regex("<resources\\s*/>").find(content) ?: return false
				content.replaceRange(empty.range, "<resources>\n    $element\n</resources>")
			}
		values.mkdirs()
		file.writeText(updated)
		return true
	}

	/**
	 * The file at [path], absolute or relative to the project, if it is strictly inside the project.
	 */
	fun resolveInside(
		projectDir: File,
		path: String,
	): File? {
		if (path.isBlank()) return null
		val root = projectDir.canonicalFile
		val file = File(path).let { if (it.isAbsolute) it else File(root, path) }.canonicalFile
		return file.takeIf { it.path.startsWith(root.path + File.separator) }
	}

	private fun escape(value: String): String {
		val escaped =
			value
				.replace("\\", "\\\\")
				.replace("&", "&amp;")
				.replace("<", "&lt;")
				.replace(">", "&gt;")
				.replace("'", "\\'")
				.replace("\"", "\\\"")
				.replace("\n", "\\n")
		return if (escaped.startsWith("@") || escaped.startsWith("?")) "\\$escaped" else escaped
	}
}
