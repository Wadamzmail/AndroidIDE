package dev.mutwakil.androidide.projects.util

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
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
	fun `a library without sources has none`() {
		val jar = File(gradle, "caches/modules-2/files-2.1/com.a/lib/1.0/h1/lib-1.0.jar")

		assertThat(sources.find(jar, "com/a/B.class", "B").toList()).isEmpty()
		assertThat(sources.find(File("/lib.jar"), "com/a/B.class", "B").toList()).isEmpty()
	}
}
