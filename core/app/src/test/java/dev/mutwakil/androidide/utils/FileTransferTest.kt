package dev.mutwakil.androidide.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

class FileTransferTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var root: File

	@Before
	fun setUp() {
		root = folder.newFolder("project")
		write("src/a.txt", "a")
		write("src/deep/b.txt", "b")
		File(root, "other").mkdirs()
	}

	private fun write(
		path: String,
		text: String,
	) = File(root, path).apply { parentFile!!.mkdirs() }.writeText(text)

	private fun File.content() = walk().filter { it.isFile }.associate { it.toRelativeString(this) to it.readText() }

	@Test
	fun `a copy never takes the place of a file`() {
		val file = File(root, "src/a.txt")
		val names = List(3) { FileTransfer.copy(file, file.parentFile!!).name }

		assertThat(names).containsExactly("a_copy.txt", "a_copy2.txt", "a_copy3.txt").inOrder()
		assertThat(FileTransfer.copy(file, File(root, "other")).name).isEqualTo("a.txt")
		assertThat(file.readText()).isEqualTo("a")
	}

	@Test
	fun `only files have extensions`() {
		write("src/.gitignore", "")
		File(root, "v1.2").mkdirs()
		assertThat(FileTransfer.copy(File(root, "src/.gitignore"), File(root, "src")).name).isEqualTo(".gitignore_copy")
		assertThat(FileTransfer.copy(File(root, "v1.2"), root).name).isEqualTo("v1.2_copy")
	}

	@Test
	fun `a directory is copied with all that is in it, and links stay links`() {
		Files.createSymbolicLink(File(root, "src/link").toPath(), File(root, "other").toPath())
		val copy = FileTransfer.copy(File(root, "src"), root)

		assertThat(copy.name).isEqualTo("src_copy")
		assertThat(copy.content()).containsExactly("a.txt", "a", "deep/b.txt", "b")
		assertThat(Files.isSymbolicLink(File(copy, "link").toPath())).isTrue()
	}

	@Test
	fun `a directory does not go into itself`() {
		val before = root.content()
		for (into in listOf("src", "src/deep")) {
			assertThrows(IOException::class.java) { FileTransfer.copy(File(root, "src"), File(root, into)) }
			assertThrows(IOException::class.java) { FileTransfer.move(File(root, "src"), File(root, into)) }
		}
		assertThat(root.content()).isEqualTo(before)
	}

	@Test
	fun `a file is moved unless its name is taken`() {
		write("other/a.txt", "mine")
		assertThrows(FileAlreadyExistsException::class.java) { FileTransfer.move(File(root, "src/a.txt"), File(root, "other")) }
		assertThat(File(root, "other/a.txt").readText()).isEqualTo("mine")

		val moved = FileTransfer.move(File(root, "src/deep"), File(root, "other"))
		assertThat(File(moved, "b.txt").readText()).isEqualTo("b")
		assertThat(File(root, "src/deep").exists()).isFalse()
		assertThat(FileTransfer.move(moved, File(root, "other"))).isEqualTo(moved)
	}
}
