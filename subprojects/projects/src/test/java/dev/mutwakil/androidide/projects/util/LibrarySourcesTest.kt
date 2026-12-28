package dev.mutwakil.androidide.projects.util

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.project.Common.LibraryInfo
import dev.mutwakil.androidide.projects.util.LibrarySources.ReadBudget
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileFilter
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibrarySourcesTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val sdk by lazy { temp.newFolder("sdk") }
	private val gradle by lazy { temp.newFolder("gradle") }
	private val sources by lazy { LibrarySources({ sdk }, { gradle }) }

	private fun write(
		file: File,
		text: String,
	) = file.apply { parentFile!!.mkdirs() }.writeText(text)

	private fun zip(
		file: File,
		vararg entries: Pair<String, String>,
	) {
		file.parentFile!!.mkdirs()
		ZipOutputStream(file.outputStream()).use { zip ->
			for ((name, text) in entries) {
				zip.putNextEntry(ZipEntry(name))
				zip.write(text.toByteArray())
			}
		}
	}

	@Test
	fun `a framework class is found in the SDK's sources of its platform`() {
		write(File(sdk, "sources/android-36/android/view/View.java"), "36")
		write(File(sdk, "sources/android-37/android/view/View.java"), "37")

		fun find(platform: String) =
			sources.find(File(sdk, "platforms/$platform/android.jar"), "android/view/View\$OnClickListener.class", "OnClickListener").toList()

		assertThat(find("android-37.0")).containsExactly(LibrarySource("View.java", "37"))
		assertThat(find("android-36")).containsExactly(LibrarySource("View.java", "36"))
		// Without the platform's own sources, the newest ones are closest.
		assertThat(find("android-35")).containsExactly(LibrarySource("View.java", "37"))
	}

	@Test
	fun `a JAR in Gradle's cache has its sources beside it`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), "com/a/B.java" to "class B {}", "com/a/c/B.java" to "other")

		val found = sources.find(File(version, "h1/lib-1.0.jar"), "com/a/B.class", "B")

		assertThat(found.toList()).containsExactly(LibrarySource("B.java", "class B {}"))
	}

	@Test
	fun `an extracted AAR is matched to its artifact, and Kotlin files by what they declare`() {
		zip(
			File(gradle, "caches/modules-2/files-2.1/androidx.compose/ui-text/1.0-rc1/h/ui-text-1.0-rc1-sources.jar"),
			"commonMain/androidx/ui/Text.kt" to "fun Text() {}",
			"commonMain/androidx/ui/Styles.kt" to "class TextStyle",
			"commonMain/androidx/ui/Other.kt" to "class Unrelated",
		)
		val jar = File(gradle, "caches/8.14/transforms/x/transformed/ui-text-1.0-rc1/jars/classes.jar")

		assertThat(sources.find(jar, "androidx/ui/TextKt.class", "Text").first().fileName).isEqualTo("Text.kt")
		assertThat(sources.find(jar, "androidx/ui/TextStyle.class", "TextStyle").map { it.fileName }.toList())
			.containsExactly("Styles.kt")
	}

	@Test
	fun `sources that are downloaded later take the place of another platform's`() {
		File(sdk, "sources/android-36/a/B.java").apply { parentFile!!.mkdirs() }.writeText("36")
		val jar = File(sdk, "platforms/android-37.0/android.jar")
		assertThat(sources.find(jar, "a/B.class", "B").toList()).containsExactly(LibrarySource("B.java", "36"))

		File(sdk, "sources/android-37.0/a/B.java").apply { parentFile!!.mkdirs() }.writeText("37")

		assertThat(sources.find(jar, "a/B.class", "B").toList()).containsExactly(LibrarySource("B.java", "37"))
	}

	@Test
	fun `a source file that is gone by the time it is read is left out`() {
		val file = File(sdk, "sources/android-36/a/B.java").apply { parentFile!!.mkdirs() }
		file.writeText("36")
		var isListed = false
		// This runs after the directory is listed and before the file is opened.
		val found =
			sources.find(File(sdk, "platforms/android-36/android.jar"), "a/B.class", "B", ReadBudget {
				isListed = true
				file.delete()
			})

		assertThat(found.toList()).isEmpty()
		assertThat(isListed).isTrue()
	}

	@Test
	fun `sources are not taken from one of several groups with such an artifact`() {
		fun add(group: String) = zip(File(gradle, "caches/modules-2/files-2.1/$group/core/1.0/h/core-1.0-sources.jar"), "a/B.java" to group)
		val jar = File(gradle, "caches/8.14/transforms/x/transformed/core-1.0/jars/classes.jar")
		add("one")
		assertThat(sources.find(jar, "a/B.class", "B").map { it.text }.toList()).containsExactly("one")

		add("two")
		assertThat(sources.find(jar, "a/B.class", "B").toList()).isEmpty()
	}

	@Test
	fun `the packed sources of a platform are read as they are`() {
		val archives = temp.newFolder("archives")
		zip(File(archives, "android-37.0.zip"), "src/android/view/View.java" to "37", "src/com/android/view/View.java" to "other")
		val sources = LibrarySources({ sdk }, { gradle }, { archives })

		fun find(platform: String) = sources.find(File(sdk, "platforms/$platform/android.jar"), "android/view/View.class", "View").toList()

		assertThat(find("android-37.0")).containsExactly(LibrarySource("View.java", "37"))
		assertThat(find("android-36")).containsExactly(LibrarySource("View.java", "37"))
	}

	@Test
	fun `a damaged archive of a platform gives way to another platform's`() {
		val archives = temp.newFolder("archives")
		write(File(archives, "android-37.0.zip"), "damaged")
		zip(File(archives, "android-36.zip"), "src/a/B.java" to "36")
		val sources = LibrarySources({ sdk }, { gradle }, { archives })

		assertThat(sources.find(File(sdk, "platforms/android-37.0/android.jar"), "a/B.class", "B").toList())
			.containsExactly(LibrarySource("B.java", "36"))
	}

	@Test
	fun `only the archive that is chosen is opened`() {
		val archives = temp.newFolder("archives")
		for (level in 35..37) zip(File(archives, "android-$level.zip"), "src/a/B.java" to "$level")
		val opened = mutableListOf<String>()

		class Archive(
			file: File,
		) : File(file.path) {
			override fun isFile() = super.isFile().also { opened += name }
		}
		val directory =
			object : File(archives.path) {
				override fun listFiles(filter: FileFilter) = super.listFiles(filter)?.map(::Archive)?.toTypedArray()
			}
		val sources = LibrarySources({ sdk }, { gradle }, { directory })

		assertThat(sources.find(File(sdk, "platforms/android-36/android.jar"), "a/B.class", "B").toList())
			.containsExactly(LibrarySource("B.java", "36"))
		assertThat(opened).containsExactly("android-36.zip")
	}

	@Test
	fun `the stubs of a platform can be below any directory`() {
		val jar = File(sdk, "platforms/android-37.0/android.jar")
		zip(File(jar.parentFile, "android-stubs-src.jar"), "stubs/a/B.java" to "stub")

		assertThat(sources.find(jar, "a/B.class", "B").toList()).containsExactly(LibrarySource("B.java", "stub"))
	}

	@Test
	fun `the packages of a library can be below several directories`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), "src/main/java/com/a/B.java" to "class B {}")

		assertThat(sources.find(File(version, "h1/lib-1.0.jar"), "com/a/B.class", "B").toList())
			.containsExactly(LibrarySource("B.java", "class B {}"))
	}

	@Test
	fun `the stubs of a platform follow its sources`() {
		val jar = File(sdk, "platforms/android-37.0/android.jar")
		zip(File(jar.parentFile, "android-stubs-src.jar"), "java/util/List.java" to "stub")
		assertThat(sources.find(jar, "java/util/List.class", "List").map { it.text }.toList()).containsExactly("stub")

		write(File(sdk, "sources/android-36/java/util/List.java"), "36")
		assertThat(sources.find(jar, "java/util/List.class", "List").map { it.text }.toList()).containsExactly("stub", "36").inOrder()

		write(File(sdk, "sources/android-37.0/java/util/List.java"), "37")
		assertThat(sources.find(jar, "java/util/List.class", "List").map { it.text }.toList()).containsExactly("37", "stub").inOrder()
	}

	@Test
	fun `an AAR with a name of its own is found by what the project says it is`() {
		zip(File(gradle, "caches/modules-2/files-2.1/androidx.ui/ui-android/1.6.0/h/ui-android-1.6.0-sources.jar"), "a/B.kt" to "class B")
		val jar = File(gradle, "caches/9.6/transforms/x/transformed/ui-release/jars/classes.jar")
		val library = LibraryInfo.newBuilder().setGroup("androidx.ui").setName("ui-android").setVersion("1.6.0").build()

		val found = LibrarySources({ sdk }, { gradle }, coordinatesOf = { if (it == jar) library else null }).find(jar, "a/B.class", "B")

		assertThat(found.toList()).containsExactly(LibrarySource("B.kt", "class B"))
	}

	/** 40 files of 1 MB that all mention `f`; the class itself is in none. */
	private fun largeLibrary(): File {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		val text = "fun f() {}" + " ".repeat(1024 * 1024)
		zip(File(version, "h2/lib-1.0-sources.jar"), *Array(40) { "com/a/F$it.kt" to text })
		return File(version, "h1/lib-1.0.jar")
	}

	@Test
	fun `a search stops once it has read enough`() {
		val found = sources.find(largeLibrary(), "com/a/B.class", "f").toList()

		assertThat(found.size).isIn(1..8)
	}

	@Test
	fun `the searches of one request share what they may read`() {
		val jar = largeLibrary()
		val budget = ReadBudget()

		assertThat(sources.find(jar, "com/a/B.class", "f", budget).toList()).isNotEmpty()
		assertThat(sources.find(jar, "com/a/B.class", "f", budget).toList()).isEmpty()
	}

	@Test
	fun `a request that has read enough opens no more archives`() {
		val jar = largeLibrary()
		var checks = 0
		val budget = ReadBudget { checks++ }
		sources.find(jar, "com/a/B.class", "f", budget).toList()
		val checksBefore = checks

		assertThat(sources.find(jar, "com/a/B.class", "f", budget).toList()).isEmpty()
		assertThat(checks).isEqualTo(checksBefore)
	}

	@Test
	fun `a request passes each entry once, and no more than it may`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), *Array(2_500) { "com/a/F$it.kt" to "class F$it" }, "com/a/Declarations.kt" to "class Wanted")
		val jar = File(version, "h1/lib-1.0.jar")

		fun find(budget: ReadBudget) = sources.find(jar, "com/a/Wanted.class", "Wanted", budget).toList()
		val budget = ReadBudget(entriesLeft = 2_501)

		assertThat(find(budget)).hasSize(1)
		assertThat(find(budget)).isEmpty()
		assertThat(find(ReadBudget(entriesLeft = 2_500))).isEmpty()
	}

	@Test
	fun `a declaration is found behind thousands of files`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), *Array(2_500) { "com/a/F$it.kt" to "class F$it" }, "com/a/Declarations.kt" to "class Wanted")

		val found = sources.find(File(version, "h1/lib-1.0.jar"), "com/a/Wanted.class", "Wanted").toList()

		assertThat(found).containsExactly(LibrarySource("Declarations.kt", "class Wanted"))
	}

	@Test
	fun `a file above the limit is left out`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), "com/a/B.java" to "x".repeat(3 * 1024 * 1024), "com/a/B.kt" to "class B")

		val found = sources.find(File(version, "h1/lib-1.0.jar"), "com/a/B.class", "B")

		assertThat(found.map { it.fileName }.toList()).containsExactly("B.kt")
	}

	@Test
	fun `a search can be cancelled before each file`() {
		var reads = 0
		val found = sources.find(largeLibrary(), "com/a/B.class", "f", ReadBudget { if (++reads == 3) throw CancellationException() })

		assertThrows(CancellationException::class.java) { found.toList() }
		assertThat(reads).isEqualTo(3)
	}

	@Test
	fun `listing an archive can be cancelled, and finds the class behind any number of files`() {
		val version = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0")
		zip(File(version, "h2/lib-1.0-sources.jar"), *Array(5_000) { "com/a/F$it.kt" to "" }, "com/a/B.kt" to "class B")
		val jar = File(version, "h1/lib-1.0.jar")

		assertThat(sources.find(jar, "com/a/B.class", "B").first()).isEqualTo(LibrarySource("B.kt", "class B"))

		var checks = 0
		val found = sources.find(jar, "com/a/C.class", "x", ReadBudget { if (++checks == 10) throw CancellationException() })
		assertThrows(CancellationException::class.java) { found.toList() }
	}

	@Test
	fun `a library without sources has none`() {
		val jar = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0/h1/lib-1.0.jar")

		assertThat(sources.find(jar, "com/a/B.class", "B").toList()).isEmpty()
		assertThat(sources.find(File("/lib.jar"), "com/a/B.class", "B").toList()).isEmpty()
	}
}
