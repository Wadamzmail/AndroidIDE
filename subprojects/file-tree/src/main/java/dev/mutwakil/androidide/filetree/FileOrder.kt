package dev.mutwakil.androidide.filetree

import java.io.File

/** Orders names without regard to case, and numbers in them by their value: a2 is before a10. */
internal object NameOrder : Comparator<String> {
	override fun compare(
		a: String,
		b: String,
	): Int {
		var i = 0
		var j = 0
		while (i < a.length && j < b.length) {
			if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
				val x = a.numberAt(i)
				val y = b.numberAt(j)
				i += x.length
				j += y.length
				val result = compareNumbers(x.trimStart('0'), y.trimStart('0'))
				if (result != 0) return result
			} else {
				val result = a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
				if (result != 0) return result
			}
		}
		val result = (a.length - i).compareTo(b.length - j)
		return if (result != 0) result else a.compareTo(b)
	}

	private fun compareNumbers(
		a: String,
		b: String,
	): Int = if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)

	private fun Char.isAsciiDigit() = this in '0'..'9'

	private fun String.numberAt(start: Int) = substring(start).takeWhile { it.isAsciiDigit() }
}

/** The directories and the files of [directories], both in the order in which they are shown. */
internal class Listing(
	directories: List<File>,
) {
	val directories: List<File>
	val files: List<File>

	constructor(directory: File) : this(listOf(directory))

	init {
		val all = directories.flatMap { it.listFiles().orEmpty().asList() }.filterNot { it.name in HIDDEN }
		val (first, last) = all.partition { it.isDirectory }
		this.directories = first.sortedWith(BY_NAME)
		files = last.sortedWith(BY_NAME)
	}

	private companion object {
		/** Android Studio does not show these either. */
		val HIDDEN = setOf(".git", ".DS_Store")
		val BY_NAME = compareBy(NameOrder, File::getName)
	}
}
