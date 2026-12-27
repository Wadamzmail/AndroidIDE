package dev.mutwakil.androidide.lsp.kotlin.utils

import com.facebook.ktfmt.format.Formatter
import org.slf4j.LoggerFactory

private const val MAX_WIDTH = 100
private const val KTFMT_UNIT = "    "

private val logger = LoggerFactory.getLogger("StubWrapping")

/**
 * Lays out a generated member the way ktfmt would, keeping the file's own [indent] and [unit].
 *
 * Only the stub is formatted: formatting the whole file would restyle code the user did not touch.
 * A stub that already fits, or that ktfmt cannot parse, is returned unchanged.
 *
 * @param declarationPrefix what the user already typed in front of [stub], if it starts mid-declaration.
 * @param tabStop a comment marking the cursor position; it does not count towards the line width.
 */
internal fun wrapLongStub(
	stub: String,
	indent: String,
	unit: String,
	declarationPrefix: String = "",
	tabStop: String = "",
): String {
	val visible = declarationPrefix + if (tabStop.isEmpty()) stub else stub.replace(tabStop, "")
	if (visible.lineSequence().all { it.length <= MAX_WIDTH }) return stub

	val member = declarationPrefix + stub.removePrefix(indent).replace("\n$indent", "\n")
	// The wrapper indents by one ktfmt unit, the file by [indent]: give ktfmt the width that is really left.
	val style = Formatter.KOTLINLANG_FORMAT.copy(maxWidth = MAX_WIDTH + KTFMT_UNIT.length - indent.length)
	val formatted =
		try {
			Formatter.format(style, "class Stub {\n$member\n}\n")
		} catch (error: Throwable) {
			// ktfmt reports some failures as Errors; a failure here must not cost the completion.
			logger.warn("Cannot format a generated member", error)
			return stub
		}

	val lines =
		formatted
			.trimEnd()
			.lines()
			.drop(1)
			.dropLast(1)
			.map { line ->
				var code = line.removePrefix(KTFMT_UNIT)
				var depth = 0
				while (code.startsWith(KTFMT_UNIT)) {
					code = code.removePrefix(KTFMT_UNIT)
					depth++
				}
				unit.repeat(depth) + code
			}
	val result = indent + lines.joinToString("\n$indent").removePrefix(declarationPrefix)
	return if (tabStop.isEmpty()) result else result.replace(" $tabStop", tabStop)
}
