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
		val all = directories.map(DirectoryContents::of)
		this.directories = merge(all.map { it.directories })
		files = merge(all.map { it.files })
	}

	private fun merge(lists: List<List<File>>) = lists.filter { it.isNotEmpty() }.let { it.singleOrNull() ?: it.flatten().sortedWith(BY_NAME) }

	private companion object {
		val BY_NAME = compareBy(NameOrder, File::getName)
	}
}

/**
 * What is in a directory, in the order in which it is shown. It is kept until the time of the directory changes, as it
 * does when something in it is made, deleted or renamed. To read it, the system has to be asked about each of its files.
 */
internal class DirectoryContents private constructor(
	private val modified: Long,
	val directories: List<File>,
	val files: List<File>,
) {
	companion object {
		/** Android Studio does not show these either. */
		private val HIDDEN = setOf(".git", ".DS_Store")

		/** Something can change within the precision of the time, after the directory was read. */
		private const val PRECISION = 2000L
		private const val MAX_KEPT = 2000

		private val kept =
			object : LinkedHashMap<File, DirectoryContents>(16, 0.75f, true) {
				override fun removeEldestEntry(eldest: Map.Entry<File, DirectoryContents>) = size > MAX_KEPT
			}

		fun of(directory: File): DirectoryContents {
			val modified = directory.lastModified()
			synchronized(kept) { kept[directory] }?.let { if (it.modified == modified) return it }
			val now = System.currentTimeMillis()
			val listed = directory.list()
			val names = listed.orEmpty().filterNot { it in HIDDEN }.sortedWith(NameOrder)
			val (directories, files) = names.map { File(directory, it) }.partition { it.isDirectory }
			val contents = DirectoryContents(modified, directories, files)
			synchronized(kept) { if (listed != null && modified != 0L && now - modified > PRECISION) kept[directory] = contents else kept.remove(directory) }
			return contents
		}
	}
}
