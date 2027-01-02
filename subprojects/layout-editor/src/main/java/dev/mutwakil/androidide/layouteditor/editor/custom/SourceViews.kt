package dev.mutwakil.androidide.layouteditor.editor.custom

import android.view.View
import java.io.File

/** Reads what the project's views extend from their sources in [roots], to show them before they are built. */
internal class SourceViews(
	private val roots: Collection<File>,
) {
	private class Source(
		val file: File,
		val text: String,
	)

	private val sources = HashMap<String, Source?>()

	/** The files of classes by their names, wherever in the roots they are. */
	private val files =
		lazy {
			val found = HashMap<String, File>()
			for (file in roots.asSequence().flatMap(File::walkTopDown).filter(::isSource)) {
				val text = withoutComments(file)
				val packageName = packageOf(text)
				for (match in CLASS.findAll(text)) {
					val name = match.groupValues[1]
					found.putIfAbsent(if (packageName.isEmpty()) name else "$packageName.$name", file)
				}
			}
			found
		}

	/** Reads every source once if the class is not in a directory of its package, so this is not for the main thread. */
	fun fileOf(className: String): File? = sourceOf(className)?.file ?: files.value[className]

	/** The closest superclass of [className] that the IDE has, or `null` if it has none but [View]. */
	fun superclassOf(className: String): Class<*>? {
		val visited = HashSet<String>()

		fun closest(name: String): Class<*>? {
			if (!visited.add(name)) return null
			val source =
				sourceOf(name)
					?: (if (files.isInitialized()) files.value[name] else null)?.let { Source(it, withoutComments(it)) }
					?: return null
			return supertypesOf(name, source.text).firstNotNullOfOrNull { type ->
				candidates(type, name.substringBeforeLast('.', ""), source.text).firstNotNullOfOrNull { ideClass(it) ?: closest(it) }
			}
		}
		return closest(className).takeIf { it != View::class.java }
	}

	private fun ideClass(name: String): Class<*>? =
		runCatching { Class.forName(name, false, javaClass.classLoader) }.getOrNull()?.takeIf(View::class.java::isAssignableFrom)

	private fun sourceOf(className: String): Source? =
		sources.getOrPut(className) {
			val simpleName = className.substringAfterLast('.')
			val declaration = Regex("\\bclass\\s+${Regex.escape(simpleName)}\\b")
			val packageName = className.substringBeforeLast('.', "")
			// Kotlin directories may leave out the start of the package, and files are not named after classes.
			generateSequence(packageName) { if (it.isEmpty()) null else it.substringAfter('.', "") }
				.flatMap { path -> roots.asSequence().map { File(it, path.replace('.', '/')) } }
				.flatMap { dir ->
					dir
						.listFiles()
						.orEmpty()
						.filter(::isSource)
						.sortedByDescending { it.nameWithoutExtension == simpleName }
						.asSequence()
				}.map { Source(it, withoutComments(it)) }
				.firstOrNull { declaration.containsMatchIn(it.text) && packageOf(it.text) == packageName }
		}

	private fun candidates(
		type: String,
		packageName: String,
		text: String,
	): List<String> {
		if ('.' in type) return listOf(type)
		val imports = IMPORT.findAll(text).map { it.groupValues[1] to it.groupValues[2] }.toList()
		imports.firstOrNull { (name, alias) -> alias.ifEmpty { name.substringAfterLast('.') } == type }?.let { return listOf(it.first) }
		val packages = listOf(packageName) + imports.filter { it.first.endsWith(".*") }.map { it.first.removeSuffix(".*") }
		return packages.map { if (it.isEmpty()) type else "$it.$type" }
	}

	internal companion object {
		private val COMMENT = Regex("/\\*.*?\\*/|//[^\\n]*", RegexOption.DOT_MATCHES_ALL)
		private val PACKAGE = Regex("^\\s*package\\s+([\\w.]+)", RegexOption.MULTILINE)
		private val IMPORT = Regex("^\\s*import\\s+([\\w.]*\\w(?:\\.\\*)?)(?:\\s+as\\s+(\\w+))?", RegexOption.MULTILINE)
		private val TYPE = Regex("\\s*([\\w.]+)")
		private val EXTENDS = Regex("\\bextends\\s+([\\w.]+)")

		private val CLASS = Regex("\\bclass\\s+(\\w+)")

		private fun isSource(file: File) = file.isFile && (file.extension == "kt" || file.extension == "java")

		private fun withoutComments(file: File): String = file.readText().replace(COMMENT, " ")

		private fun packageOf(text: String): String = PACKAGE.find(text)?.groupValues?.get(1).orEmpty()

		/** The names after `extends` in Java, or after the colon in Kotlin, where interfaces are among them. */
		fun supertypesOf(
			className: String,
			text: String,
		): List<String> {
			val name = Regex("\\bclass\\s+${Regex.escape(className.substringAfterLast('.'))}\\b").find(text) ?: return emptyList()
			var at = skipBrackets(text, name.range.last + 1, '<', '>')
			val header = text.substring(at, text.indexOf('{', at).takeIf { it >= 0 } ?: text.length)
			EXTENDS.find(header)?.let { return listOf(it.groupValues[1]) }

			// Past the primary constructor, which has colons of its own.
			while (at < text.length && text[at] != ':') {
				if (text[at] == '{') return emptyList()
				at = if (text[at] == '(') skipBrackets(text, at, '(', ')') else at + 1
			}
			val types = mutableListOf<String>()
			do {
				val type = TYPE.matchAt(text, at + 1) ?: break
				types += type.groupValues[1]
				at = skipBrackets(text, type.range.last + 1, '<', '>')
				at = skipBrackets(text, at, '(', ')')
				while (at < text.length && text[at].isWhitespace()) at++
			} while (at < text.length && text[at] == ',')
			return types
		}

		/** The index after the brackets that start at [start], or [start] if none do. */
		private fun skipBrackets(
			text: String,
			start: Int,
			open: Char,
			close: Char,
		): Int {
			val first = (start until text.length).firstOrNull { !text[it].isWhitespace() } ?: return start
			if (text[first] != open) return start
			var depth = 0
			for (i in first until text.length) {
				if (text[i] == open) depth++
				if (text[i] == close && --depth == 0) return i + 1
			}
			return text.length
		}
	}
}
