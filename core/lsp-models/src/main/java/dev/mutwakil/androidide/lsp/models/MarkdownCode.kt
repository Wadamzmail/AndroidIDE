package dev.mutwakil.androidide.lsp.models

/** Writes code into Markdown so that it is shown as it is, whatever backticks it has. */
object MarkdownCode {
	private val BACKTICKS = Regex("`+")

	fun inline(code: String): String {
		if (code.isEmpty()) return ""
		val delimiter = "`".repeat(longestRun(code) + 1)
		return if (delimiter.length == 1) "`$code`" else "$delimiter $code $delimiter"
	}

	fun block(
		code: String,
		language: String = "",
	): String {
		val fence = "`".repeat(maxOf(3, longestRun(code) + 1))
		return "$fence$language\n$code\n$fence"
	}

	private fun longestRun(code: String): Int = BACKTICKS.findAll(code).maxOfOrNull { it.value.length } ?: 0
}
