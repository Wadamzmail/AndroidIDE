package dev.mutwakil.androidide.lsp.models

/**
 * Reads documentation comments. A comment is given as written, or already without its asterisks as
 * javac hands it over.
 */
object DocComments {
	@JvmStatic
	fun parseJavadoc(comment: String): Documentation = parse(comment, ::javadocToMarkdown)

	@JvmStatic
	fun parseKDoc(comment: String): Documentation = parse(comment, ::kdocToMarkdown)

	/** What [comment], a KDoc or Javadoc, says about the parameter or property [name]; null if nothing. */
	@JvmStatic
	fun describeMember(
		comment: String,
		name: String,
		isKDoc: Boolean,
	): String? =
		blocksOf(comment)
			.drop(1)
			.mapNotNull(::tagOf)
			.filter { it.name == "param" || it.name == "property" }
			.map { it.splitName() }
			.firstOrNull { (tagged, _) -> tagged == name }
			?.second
			?.let { if (isKDoc) kdocToMarkdown(it) else javadocToMarkdown(it) }
			?.takeIf(String::isNotBlank)

	private fun parse(
		comment: String,
		toMarkdown: (String) -> String,
	): Documentation {
		val blocks = blocksOf(comment)
		val description = StringBuilder(toMarkdown(blocks.first()))
		val entries = sortedMapOf<SectionKind, MutableList<String>>()
		for (tag in blocks.drop(1).mapNotNull(::tagOf)) {
			if (tag.name == "constructor") {
				description.append("\n\n").append(toMarkdown(tag.content))
				continue
			}
			val kind = SECTIONS[tag.name] ?: continue
			val entry =
				when (kind) {
					SectionKind.PARAMETERS, SectionKind.PROPERTIES, SectionKind.THROWS -> {
						val (name, text) = tag.splitName()
						if (name.isEmpty()) continue
						listOf(code(name), toMarkdown(text)).filter(String::isNotBlank).joinToString(" – ")
					}

					SectionKind.SAMPLES -> code(tag.content.trim())
					SectionKind.SEE_ALSO -> seeAlso(tag.content.trim(), toMarkdown)
					else -> toMarkdown(tag.content)
				}
			if (entry.isNotBlank()) entries.getOrPut(kind, ::mutableListOf).add(entry)
		}
		return Documentation(
			description.toString().trim(),
			entries.map { (kind, texts) -> Documentation.Section(kind, texts) },
		)
	}

	private val SECTIONS =
		mapOf(
			"param" to SectionKind.PARAMETERS,
			"property" to SectionKind.PROPERTIES,
			"receiver" to SectionKind.RECEIVER,
			"return" to SectionKind.RETURNS,
			"returns" to SectionKind.RETURNS,
			"throws" to SectionKind.THROWS,
			"exception" to SectionKind.THROWS,
			"sample" to SectionKind.SAMPLES,
			"see" to SectionKind.SEE_ALSO,
			"since" to SectionKind.SINCE,
			"author" to SectionKind.AUTHORS,
			"deprecated" to SectionKind.DEPRECATED,
		)

	private class Tag(
		val name: String,
		val content: String,
	) {
		/** The name a `@param` or `@throws` starts with, and the text about it. KDoc also allows `[name]`. */
		fun splitName(): Pair<String, String> {
			val text = content.trim()
			val end = text.indexOfFirst(Char::isWhitespace).let { if (it < 0) text.length else it }
			return text.substring(0, end).removeSurrounding("[", "]") to text.substring(end).trim()
		}
	}

	private fun tagOf(block: String): Tag? =
		TAG.find(block)?.let { Tag(it.groupValues[1], block.substring(it.range.last + 1)) }

	private val TAG = Regex("""^\s*@([A-Za-z]+)""")

	/** The description, then one block for each block tag. A tag inside a code block is text. */
	private fun blocksOf(comment: String): List<String> {
		val blocks = mutableListOf(StringBuilder())
		var inFence = false
		var inPre = false
		for (line in contentLines(comment)) {
			if (!inFence && !inPre && TAG.containsMatchIn(line)) blocks += StringBuilder()
			blocks.last().append(line).append('\n')
			if (line.trimStart().startsWith("```")) inFence = !inFence
			if (line.contains("<pre", ignoreCase = true)) inPre = true
			if (line.contains("</pre", ignoreCase = true)) inPre = false
		}
		return blocks.map(StringBuilder::toString)
	}

	private fun contentLines(comment: String): List<String> {
		val text = comment.trim()
		if (!text.startsWith("/**")) return comment.lines()
		return text
			.removePrefix("/**")
			.removeSuffix("*/")
			.lines()
			.mapIndexed { index, line ->
				// Only one space after the asterisk belongs to the comment; more is the text's own indentation.
				if (index == 0) line.trimStart() else line.trimStart().let { if (it.startsWith("*")) it.drop(1).removePrefix(" ") else line }
			}
	}

	private fun seeAlso(
		content: String,
		toMarkdown: (String) -> String,
	): String {
		if (content.startsWith("<") || content.startsWith("\"")) return toMarkdown(content)
		return code(content.removeSurrounding("[", "]").removePrefix("#").replace('#', '.').substringBefore('\n'))
	}

	/** KDoc is Markdown already, except that it links to declarations by name. */
	private fun kdocToMarkdown(text: String): String {
		val result = StringBuilder()
		var inFence = false
		for (line in text.trimIndent().trim('\n').lines()) {
			val isFence = line.trimStart().startsWith("```")
			if (isFence) inFence = !inFence
			result.append(if (inFence || isFence) line else linkNamesToCode(line)).append('\n')
		}
		return result.toString().trim()
	}

	private fun linkNamesToCode(line: String): String =
		KDOC_LINK.replace(line) { match ->
			val (codeSpan, label, target) = match.destructured
			when {
				codeSpan.isNotEmpty() -> codeSpan
				label.isNotEmpty() -> if (label.startsWith('`')) label else code(label)
				else -> code(target)
			}
		}

	// A code span, [label][declaration], or [declaration] that no "(url)" follows.
	private val KDOC_LINK = Regex("""(`[^`]*`)|\[([^\]\[]+)]\[[\w.`]+]|\[([\w.`]+)](?![(\[:])""")

	private fun code(text: String): String = if (text.isEmpty()) "" else if ('`' in text) "`` $text ``" else "`$text`"

	private fun javadocToMarkdown(text: String): String = JavadocWriter().write(text)

	/** Turns Javadoc's HTML and inline tags into Markdown. Unknown or unclosed markup leaves its text. */
	private class JavadocWriter {
		private val out = StringBuilder()
		private val lists = ArrayDeque<Int?>()
		private var preDepth = 0
		private var codeDepth = 0

		private val isLiteral: Boolean
			get() = preDepth > 0 || codeDepth > 0

		fun write(html: String): String {
			appendAll(html)
			if (preDepth > 0) closePre()
			if (codeDepth > 0) out.append('`')
			return out.toString().replace(BLANK_LINES, "\n\n").trim()
		}

		private fun appendAll(html: String) {
			var index = 0
			while (index < html.length) {
				index =
					when {
						html.startsWith("{@", index) -> inlineTag(html, index)
						html.startsWith("<!--", index) -> html.indexOf("-->", index).let { if (it < 0) html.length else it + 3 }
						html[index] == '<' -> element(html, index)
						html[index] == '&' -> entity(html, index)
						else -> index.also { character(html[it]) } + 1
					}
			}
		}

		private fun character(char: Char) {
			when {
				preDepth > 0 -> out.append(char)
				char.isWhitespace() -> space()
				codeDepth == 0 && char in MARKDOWN_SPECIALS -> out.append('\\').append(char)
				codeDepth > 0 && char == '`' -> out.append('\'')
				else -> out.append(char)
			}
		}

		private fun space() {
			if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
		}

		private fun inlineTag(
			html: String,
			start: Int,
		): Int {
			var depth = 0
			var end = start
			while (end < html.length) {
				if (html[end] == '{') depth++
				if (html[end] == '}' && --depth == 0) break
				end++
			}
			val body = html.substring(start + 2, end.coerceAtMost(html.length))
			val name = body.takeWhile(Char::isLetter)
			val content = body.drop(name.length).trim()
			when (name) {
				"code" -> codeSpan(if (preDepth > 0) body.drop(name.length).removePrefix(" ") else content)
				"literal" -> content.forEach(::character)
				"link", "linkplain" -> link(content, isPlain = name == "linkplain")
				"value" -> codeSpan(content.removePrefix("#").replace('#', '.'))
				"inheritDoc", "docRoot" -> Unit
				else -> appendAll(content)
			}
			return (end + 1).coerceAtMost(html.length)
		}

		private fun link(
			content: String,
			isPlain: Boolean,
		) {
			// The target may hold spaces inside its parameter list.
			var depth = 0
			val end =
				content.indices.firstOrNull { index ->
					when (content[index]) {
						'(' -> depth++
						')' -> depth--
					}
					depth == 0 && content[index].isWhitespace()
				} ?: content.length
			val label = content.substring(end).trim()
			val shown = label.ifEmpty { content.substring(0, end).removePrefix("#").replace('#', '.') }
			if (isPlain && label.isNotEmpty()) appendAll(shown) else codeSpan(shown.replace(LABEL_MARKUP, ""))
		}

		private fun codeSpan(text: String) {
			if (preDepth > 0) {
				out.append(decodeEntities(text))
				return
			}
			if (codeDepth++ == 0) out.append('`')
			decodeEntities(text).forEach(::character)
			if (--codeDepth == 0) out.append('`')
		}

		private fun element(
			html: String,
			start: Int,
		): Int {
			val match = HTML_TAG.matchAt(html, start)
			if (match == null) {
				character('<')
				return start + 1
			}
			val name = match.groupValues[2].lowercase()
			if (match.groupValues[1].isEmpty()) open(name) else close(name)
			return match.range.last + 1
		}

		private fun open(name: String) {
			when (name) {
				"pre" -> if (preDepth++ == 0) out.trimEndSpaces().append("\n\n```\n")
				"code", "tt", "samp", "kbd" -> if (preDepth == 0 && codeDepth++ == 0) out.append('`')
				"b", "strong" -> if (!isLiteral) out.append("**")
				"i", "em", "var", "cite", "dfn" -> if (!isLiteral) out.append('*')
				"h1", "h2", "h3", "h4", "h5", "h6" -> if (!isLiteral) out.trimEndSpaces().append("\n\n**")
				"p", "div", "table", "blockquote", "dl" -> paragraph()
				"br" -> if (preDepth > 0) out.append('\n') else out.trimEndSpaces().append("  \n")
				"hr" -> if (!isLiteral) out.trimEndSpaces().append("\n\n---\n\n")
				"tr", "dt", "dd" -> if (!isLiteral) out.trimEndSpaces().append("  \n")
				"td", "th" -> if (!isLiteral) space()
				"ul" -> openList(null)
				"ol" -> openList(1)
				"li" -> openItem()
			}
		}

		private fun close(name: String) {
			when (name) {
				"pre" -> if (preDepth > 0 && --preDepth == 0) closePre()
				"code", "tt", "samp", "kbd" -> if (preDepth == 0 && codeDepth > 0 && --codeDepth == 0) out.append('`')
				"b", "strong" -> if (!isLiteral) out.trimEndSpaces().append("**")
				"i", "em", "var", "cite", "dfn" -> if (!isLiteral) out.trimEndSpaces().append('*')
				"h1", "h2", "h3", "h4", "h5", "h6" -> if (!isLiteral) out.trimEndSpaces().append("**\n\n")
				"p", "div", "table", "blockquote", "dl" -> paragraph()
				"ul", "ol" -> if (lists.removeLastOrNull() != null || lists.isEmpty()) paragraph()
			}
		}

		private fun paragraph() {
			if (!isLiteral) out.trimEndSpaces().append("\n\n")
		}

		private fun openList(firstNumber: Int?) {
			if (isLiteral) return
			if (lists.isEmpty()) paragraph()
			lists.addLast(firstNumber)
		}

		private fun openItem() {
			if (isLiteral) return
			val number = lists.lastOrNull()
			if (lists.isNotEmpty()) lists[lists.lastIndex] = number?.plus(1)
			out.trimEndSpaces().append('\n')
			repeat(lists.size - 1) { out.append("    ") }
			out.append(if (number == null) "- " else "$number. ")
		}

		private fun closePre() {
			preDepth = 0
			while (out.isNotEmpty() && out.last().isWhitespace()) out.setLength(out.length - 1)
			out.append("\n```\n\n")
		}

		private fun entity(
			html: String,
			start: Int,
		): Int {
			val match = ENTITY.matchAt(html, start)
			val decoded = match?.let(::decode)
			if (decoded == null) {
				character('&')
				return start + 1
			}
			decoded.forEach { if (it == '\u00a0') space() else character(it) }
			return match.range.last + 1
		}

		private fun StringBuilder.trimEndSpaces(): StringBuilder {
			while (isNotEmpty() && last() == ' ') setLength(length - 1)
			return this
		}
	}

	private const val MARKDOWN_SPECIALS = "\\`*_[]<>#"
	private val HTML_TAG = Regex("""<(/?)([A-Za-z][A-Za-z0-9]*)(?:\s[^<>]*)?/?>""")
	private val LABEL_MARKUP = Regex("""</?(?:b|i|em|strong|code|tt|var)>""")
	private val ENTITY = Regex("""&(#\d+|#[xX][0-9a-fA-F]+|[A-Za-z]+);""")
	private val BLANK_LINES = Regex("""\n[ \t]*\n\s*\n""")

	private val NAMED_ENTITIES =
		mapOf(
			"lt" to "<",
			"gt" to ">",
			"amp" to "&",
			"quot" to "\"",
			"apos" to "'",
			"nbsp" to "\u00a0",
			"ndash" to "–",
			"mdash" to "—",
			"hellip" to "…",
			"copy" to "©",
			"reg" to "®",
			"trade" to "™",
			"times" to "×",
			"le" to "≤",
			"ge" to "≥",
			"ne" to "≠",
			"rarr" to "→",
			"larr" to "←",
			"infin" to "∞",
			"lsquo" to "‘",
			"rsquo" to "’",
			"ldquo" to "“",
			"rdquo" to "”",
			"bull" to "•",
		)

	private fun decodeEntities(text: String): String = ENTITY.replace(text) { decode(it) ?: it.value }

	private fun decode(match: MatchResult): String? {
		val name = match.groupValues[1]
		if (!name.startsWith("#")) return NAMED_ENTITIES[name]
		val codePoint = if (name[1] in "xX") name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
		return codePoint?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }
	}
}
