package dev.mutwakil.androidide.editor.ui.hover

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import dev.mutwakil.androidide.editor.schemes.IDEColorScheme
import dev.mutwakil.androidide.editor.schemes.StyleDef
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * Colours short pieces of Java and Kotlin with the styles the editor's theme has for them. A signature
 * is no complete source file, so it is read token by token and not parsed.
 */
internal class CodeHighlighter(
	private val scheme: EditorColorScheme,
) {
	fun highlight(
		code: String,
		language: String?,
	): CharSequence {
		val result = SpannableString(code)
		val keywords = KEYWORDS[normalize(language)] ?: return result
		for (token in TOKEN.findAll(code)) {
			val style = styleOf(token, code, keywords, language) ?: continue
			val end = token.range.last + 1
			result.setSpan(ForegroundColorSpan(scheme.getColor(style.fg)), token.range.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			val typeface = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
			if (typeface != 0) result.setSpan(StyleSpan(typeface), token.range.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		return result
	}

	private fun styleOf(
		token: MatchResult,
		code: String,
		keywords: Set<String>,
		language: String?,
	): StyleDef? {
		val text = token.value
		var after = token.range.last + 1
		while (after < code.length && code[after] == ' ') after++
		val next = code.getOrNull(after)
		return when {
			text.startsWith("//") || text.startsWith("/*") -> style(language, "comment", EditorColorScheme.COMMENT)
			text[0] == '"' || text[0] == '\'' -> style(language, "string", EditorColorScheme.LITERAL)
			text[0] == '@' -> style(language, "attribute", EditorColorScheme.ANNOTATION)
			text[0].isDigit() -> style(language, "number", EditorColorScheme.LITERAL)
			text in keywords -> style(language, "keyword", EditorColorScheme.KEYWORD)
			next == '(' && text[0].isLowerCase() -> style(language, "function.declaration", EditorColorScheme.FUNCTION_NAME)
			text.length > 1 && text.all { it.isUpperCase() || it.isDigit() || it == '_' } -> style(language, "constant", EditorColorScheme.LITERAL)
			text[0].isUpperCase() -> style(language, "type", EditorColorScheme.IDENTIFIER_NAME)
			else -> null
		}
	}

	private fun style(
		language: String?,
		name: String,
		fallback: Int,
	): StyleDef = (scheme as? IDEColorScheme)?.getLanguageScheme(normalize(language))?.getStyles()?.get(name) ?: StyleDef(fg = fallback)

	private fun normalize(language: String?): String =
		when (val name = language?.trim()?.lowercase().orEmpty()) {
			"kotlin", "kts" -> "kt"
			else -> name
		}

	private companion object {
		val TOKEN = Regex("""//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|@?[A-Za-z_$][\w$]*|\d[\w.]*""")

		val KEYWORDS =
			mapOf(
				"java" to
					words(
						"abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally " +
							"float for if implements import instanceof int interface long native new null package private protected public record " +
							"return sealed short static strictfp super switch synchronized this throw throws transient true false try var void volatile while",
					),
				"kt" to
					words(
						"abstract actual annotation as break by class companion const constructor continue crossinline data do else entry enum expect " +
							"external false final finally for fun if import in infix init inline inner interface internal is lateinit noinline null " +
							"object open operator out override package private protected public reified return sealed super suspend tailrec this " +
							"throw true try typealias val value var vararg when where while",
					),
			)

		fun words(text: String): Set<String> = text.split(' ').toSet()
	}
}
