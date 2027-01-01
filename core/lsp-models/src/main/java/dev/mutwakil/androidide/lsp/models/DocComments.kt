package dev.mutwakil.androidide.lsp.models

/**
 * Reads documentation comments. A comment is given as written, or already without its asterisks as
 * javac hands it over.
 */
object DocComments {
	@JvmStatic
	fun parseJavadoc(comment: String): Documentation = parse(blocksOfJavadoc(comment), ::javadocToMarkdown)

	@JvmStatic
	fun parseKDoc(comment: String): Documentation = parse(blocksOfKDoc(comment), ::kdocToMarkdown)

	/** Whether the Javadoc [comment] says nothing itself, which leaves what an overridden method says. */
	@JvmStatic
	fun isInheritOnly(comment: String): Boolean = INHERIT_ONLY.matches(contentLines(comment, hasMarkdown = false).joinToString("\n"))

	// Android's regex engine rejects a lone `}`, which the JVM that runs the tests accepts.
	private val INHERIT_ONLY = Regex("""\s*(\{@inheritDoc\}\s*)?""")

	/** What [comment], a KDoc or Javadoc, says about the parameter or property [name]; null if nothing. */
	@JvmStatic
	fun describeMember(
		comment: String,
		name: String,
		isKDoc: Boolean,
	): String? =
		(if (isKDoc) blocksOfKDoc(comment) else blocksOfJavadoc(comment))
			.drop(1)
			.mapNotNull(::tagOf)
			.filter { it.name == "param" || it.name == "property" }
			.map { it.splitName() }
			.firstOrNull { (tagged, _) -> tagged == name }
			?.second
			?.let { if (isKDoc) kdocToMarkdown(it) else javadocToMarkdown(it) }
			?.takeIf(String::isNotBlank)

	private fun parse(
		blocks: List<String>,
		toMarkdown: (String) -> String,
	): Documentation {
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
						listOf(MarkdownCode.inline(name), toMarkdown(text)).filter(String::isNotBlank).joinToString(" – ")
					}

					SectionKind.SAMPLES -> MarkdownCode.inline(tag.content.trim())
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
		TAG.matchAt(block, 0)?.let { Tag(it.groupValues[1], block.substring(it.range.last + 1).trimStart()) }

	private val TAG = Regex("""[ \t]*@([A-Za-z]+)""")

	/** The description, then one block for each block tag. A tag inside code is text. */
	private fun blocksOfKDoc(comment: String): List<String> {
		val blocks = mutableListOf(StringBuilder())
		var code = MarkdownCodeLines()
		for (line in contentLines(comment, hasMarkdown = true)) {
			val isTag = !code.isCode(line) && TAG.matchesAt(line, 0)
			if (isTag) {
				blocks += StringBuilder()
				code = MarkdownCodeLines().also { it.isCode(line.trimStart()) }
			}
			blocks.last().append(line).append('\n')
		}
		return blocks.map(StringBuilder::toString)
	}

	/** Like [blocksOfKDoc]. Inline tags and `<pre>` elements that are never closed hold nothing. */
	private fun blocksOfJavadoc(comment: String): List<String> {
		val text = contentLines(comment, hasMarkdown = false).joinToString("\n")
		val literalEnds = literalEnds(text)
		val blocks = mutableListOf<String>()
		var blockStart = 0
		var index = 0
		while (index < text.length) {
			if (index > blockStart && text[index - 1] == '\n' && TAG.matchesAt(text, index)) {
				blocks += text.substring(blockStart, index)
				blockStart = index
			}
			index = (literalEnds[index] ?: index) + 1
		}
		blocks += text.substring(blockStart)
		// A comment can start with a tag.
		return if (TAG.matchesAt(blocks.first(), 0)) listOf("") + blocks else blocks
	}

	/** The last indices of the inline tags and `<pre>` elements in [text], by the first. Reads it once. */
	private fun literalEnds(text: String): Map<Int, Int> {
		val ends = hashMapOf<Int, Int>()
		val braces = ArrayDeque<Int>()
		for (index in text.indices) {
			if (text[index] == '{') braces.addLast(index)
			if (text[index] == '}') {
				val start = braces.removeLastOrNull() ?: continue
				if (text.startsWith("{@", start)) ends[start] = index
			}
		}
		var preEnd = PRE_END.find(text)
		for (preStart in PRE_START.findAll(text)) {
			while (preEnd != null && preEnd.range.first < preStart.range.last) preEnd = preEnd.next()
			ends[preStart.range.first] = (preEnd ?: break).range.last
		}
		return ends
	}

	/** The index of the brace that closes the inline tag at [start]; null when it stays open. */
	private fun inlineTagEnd(
		text: String,
		start: Int,
	): Int? {
		var depth = 0
		for (index in start until text.length) {
			if (text[index] == '{') depth++
			if (text[index] == '}' && --depth == 0) return index
		}
		return null
	}

	/** Tells, line by line, which lines of a Markdown text belong to a fenced or an indented code block. */
	private class MarkdownCodeLines {
		private var fence: String? = null
		private var isAfterBlank = true
		private var isInIndented = false

		/** How far the text of each list item around the line is indented, the innermost last. */
		private val items = ArrayDeque<Int>()

		/** To be asked about each line in turn. The fences belong to their block. */
		fun isCode(line: String): Boolean {
			val opening = fence
			if (opening != null) {
				val text = line.trim()
				if (text.length >= opening.length && text.all { it == opening[0] }) fence = null
				return true
			}
			if (line.isBlank()) {
				isAfterBlank = true
				return isInIndented
			}
			val indentation = columnsOf(line.takeWhile(Char::isWhitespace))
			val item = LIST_ITEM.matchAt(line, 0)
			// Without a blank line, text continues the item however it is indented.
			if (isAfterBlank || isInIndented || item != null) {
				while (items.isNotEmpty() && indentation < items.last()) items.removeLast()
			}
			// The text of a list item is indented too. Only what is further in is code.
			isInIndented = (isAfterBlank || isInIndented) && indentation >= (items.lastOrNull() ?: 0) + CODE_INDENTATION
			if (isInIndented) return true
			if (item != null) items.addLast(columnsOf(item.value))
			isAfterBlank = false
			fence = FENCE.matchAt(line, 0)?.groupValues?.get(1)
			return fence != null
		}
	}

	private fun contentLines(
		comment: String,
		hasMarkdown: Boolean,
	): List<String> {
		val text = comment.trim()
		if (!text.startsWith("/**")) return comment.lines()
		val lines =
			text
				.removePrefix("/**")
				.removeSuffix("*/")
				.lines()
		// Without asterisks, what all lines are indented by is the indentation of the comment. It matters
		// in Markdown only, where an indented line can be code.
		val margin =
			if (hasMarkdown) {
				lines
					.drop(1)
					.filter { it.isNotBlank() && !it.trimStart().startsWith("*") }
					.minOfOrNull { line -> line.indexOfFirst { !it.isWhitespace() } } ?: 0
			} else {
				0
			}
		return lines.mapIndexed { index, line ->
			val trimmed = line.trimStart()
			when {
				index == 0 -> trimmed
				// Only one space after the asterisk belongs to the comment; more is the text's own indentation.
				trimmed.startsWith("*") -> trimmed.drop(1).removePrefix(" ")
				else -> line.drop(margin)
			}
		}
	}

	private fun seeAlso(
		content: String,
		toMarkdown: (String) -> String,
	): String {
		if (content.startsWith("<") || content.startsWith("\"")) return toMarkdown(content)
		return MarkdownCode.inline(content.removeSurrounding("[", "]").removePrefix("#").replace('#', '.').substringBefore('\n'))
	}

	/** KDoc is Markdown already, except that it links to declarations by name. */
	private fun kdocToMarkdown(text: String): String {
		val code = MarkdownCodeLines()
		return text
			.trimIndent()
			.trim('\n')
			.lines()
			.joinToString("\n") { if (code.isCode(it)) it else linkNamesToCode(it) }
			.trimEnd()
	}

	private fun linkNamesToCode(line: String): String =
		KDOC_LINK.replace(line) { match ->
			val (codeSpan, _, label, target) = match.destructured
			when {
				codeSpan.isNotEmpty() -> codeSpan
				label.isNotEmpty() -> if (label.startsWith('`')) label else MarkdownCode.inline(label)
				else -> MarkdownCode.inline(target)
			}
		}

	// A code span, [label][declaration], or [declaration] that no "(url)" follows.
	private val KDOC_LINK = Regex("""((?<!`)(`+)(?!`).*?(?<!`)\2(?!`))|\[([^\]\[]+)]\[[\w.`]+]|\[([\w.`]+)](?![(\[:])""")

	private fun javadocToMarkdown(text: String): String = JavadocWriter().write(text)

	/** Turns Javadoc's HTML and inline tags into Markdown. Unknown or unclosed markup leaves its text. */
	private class JavadocWriter {
		private val out = StringBuilder()
		private val lists = ArrayDeque<Int?>()
		private var nesting = 0
		private var preDepth = 0
		private var codeDepth = 0

		/** Where the code that is being written starts; it gets its delimiters once it is complete. */
		private var codeStart = 0

		/** Where the text of a list item starts. A paragraph there would tear it from its marker. */
		private var itemStart = -1

		private val isLiteral: Boolean
			get() = preDepth > 0 || codeDepth > 0

		fun write(html: String): String {
			appendAll(html)
			if (preDepth > 0) closePre()
			if (codeDepth > 0) closeCode()
			return out.toString().trim()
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

		private fun appendNested(html: String) {
			nesting++
			appendAll(html)
			nesting--
		}

		private fun character(char: Char) {
			when {
				preDepth > 0 -> out.append(char)
				char.isWhitespace() -> space()
				codeDepth == 0 && char in MARKDOWN_SPECIALS -> out.append('\\').append(char)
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
			val end = inlineTagEnd(html, start) ?: html.length
			val body = html.substring(start + 2, end)
			val name = body.takeWhile(Char::isLetter)
			val content = body.drop(name.length).trim()
			when (name) {
				"code" -> codeSpan(if (preDepth > 0) body.drop(name.length).removePrefix(" ") else content)
				"literal" -> content.forEach(::character)
				"link", "linkplain" -> link(content, isPlain = name == "linkplain")
				"value" -> codeSpan(content.removePrefix("#").replace('#', '.'))
				"inheritDoc", "docRoot" -> Unit
				// Real comments nest at most a few tags.
				else -> if (nesting < MAX_NESTING) appendNested(content) else content.forEach(::character)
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
			if (isPlain && label.isNotEmpty() && nesting < MAX_NESTING) appendNested(shown) else codeSpan(decodeEntities(shown.replace(LABEL_MARKUP, "")))
		}

		private fun codeSpan(text: String) {
			if (preDepth > 0) {
				out.append(text)
				return
			}
			openCode()
			text.forEach(::character)
			closeCodeElement()
		}

		private fun openCode() {
			if (codeDepth++ == 0) codeStart = out.length
		}

		private fun closeCodeElement() {
			if (codeDepth > 0 && --codeDepth == 0) closeCode()
		}

		private fun closeCode() {
			codeDepth = 0
			out.append(MarkdownCode.inline(takeCode().trim()))
		}

		private fun takeCode(): String = out.substring(codeStart).also { out.setLength(codeStart) }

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
				"pre" -> openPre()
				"code", "tt", "samp", "kbd" -> if (preDepth == 0) openCode()
				"b", "strong" -> if (!isLiteral) out.append("**")
				"i", "em", "var", "cite", "dfn" -> if (!isLiteral) out.append('*')
				"h1", "h2", "h3", "h4", "h5", "h6" -> if (!isLiteral) blankLine().append("**")
				"p", "div", "table", "blockquote", "dl" -> paragraph()
				"br" -> if (preDepth > 0) out.append('\n') else lineBreak()
				"hr" -> if (!isLiteral) blankLine().append("---\n\n")
				"tr", "dt", "dd" -> if (!isLiteral) lineBreak()
				"td", "th" -> if (!isLiteral) space()
				"ul" -> openList(null)
				"ol" -> openList(1)
				"li" -> openItem()
			}
		}

		private fun close(name: String) {
			when (name) {
				"pre" -> if (preDepth > 0 && --preDepth == 0) closePre()
				"code", "tt", "samp", "kbd" -> if (preDepth == 0) closeCodeElement()
				"b", "strong" -> if (!isLiteral) out.trimEndSpaces().append("**")
				"i", "em", "var", "cite", "dfn" -> if (!isLiteral) out.trimEndSpaces().append('*')
				"h1", "h2", "h3", "h4", "h5", "h6" -> if (!isLiteral) out.trimEndSpaces().append("**\n\n")
				"p", "div", "table", "blockquote", "dl" -> paragraph()
				"ul", "ol" -> if (lists.removeLastOrNull() != null || lists.isEmpty()) paragraph()
			}
		}

		private fun paragraph() {
			if (!isLiteral && out.length != itemStart) blankLine()
		}

		/** Ends the text so far with one blank line. */
		private fun blankLine(): StringBuilder {
			while (out.isNotEmpty() && out.last().isWhitespace()) out.setLength(out.length - 1)
			return if (out.isEmpty()) out else out.append("\n\n")
		}

		private fun lineBreak() {
			if (codeDepth > 0) return space()
			val textEnd = out.indexOfLast { !it.isWhitespace() }
			val lineEnds = (textEnd + 1 until out.length).count { out[it] == '\n' }
			if (lineEnds < 2 && out.length != itemStart) out.trimEndSpaces().append("  \n")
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
			if (out.trimEndSpaces().lastOrNull() != '\n') out.append('\n')
			repeat((lists.size - 1).coerceAtMost(MAX_NESTING)) { out.append("    ") }
			out.append(if (number == null) "- " else "$number. ")
			itemStart = out.length
		}

		private fun openPre() {
			if (preDepth++ > 0) return
			if (codeDepth > 0) closeCode()
			blankLine()
			codeStart = out.length
		}

		private fun closePre() {
			preDepth = 0
			out.append(MarkdownCode.block(takeCode().trimEnd())).append("\n\n")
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

	private const val MAX_NESTING = 16
	private const val MARKDOWN_SPECIALS = "\\`*_[]<>#"
	private val HTML_TAG = Regex("""<(/?)([A-Za-z][A-Za-z0-9]*)(?:\s[^<>]*)?/?>""")
	private val LABEL_MARKUP = Regex("""</?(?:b|i|em|strong|code|tt|var)>""")
	private val ENTITY = Regex("""&(#\d+|#[xX][0-9a-fA-F]+|[A-Za-z]+);""")
	private val PRE_START = Regex("""<pre(?:\s[^<>]*)?>""", RegexOption.IGNORE_CASE)
	private val PRE_END = Regex("""</pre\s*>""", RegexOption.IGNORE_CASE)
	private const val CODE_INDENTATION = 4

	/** The width of [text], with tabs that end at every fourth column as in Markdown. */
	private fun columnsOf(text: String): Int = text.fold(0) { width, char -> if (char == '\t') width + 4 - width % 4 else width + 1 }
	private val LIST_ITEM = Regex("""\s*(?:[-*+]|\d+[.)])\s""")

	// What follows a fence of backticks has none, else the line is inline code.
	private val FENCE = Regex("""\s*(`{3,}(?=[^`]*$)|~{3,})""")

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
