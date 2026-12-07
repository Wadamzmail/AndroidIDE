package dev.mutwakil.androidide.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

class FileUtilsDeleteTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Test
	fun `removes a populated tree and succeeds again when it is already absent`() {
		val root = temporaryFolder.newFolder("project")
		root.resolve("src/main").apply { mkdirs() }.resolve("Main.kt").writeText("fun main() {}")
		root.resolve("README.md").writeText("project")

		assertTrue(FileUtils.delete(root))
		assertFalse(root.exists())
		assertTrue(FileUtils.delete(root))
	}

	@Test
	fun `deleting a directory tree preserves the target of a nested symbolic link`() {
		val outside = temporaryFolder.newFolder("outside")
		val source = outside.resolve("keep.txt").apply { writeText("keep me") }
		val root = temporaryFolder.newFolder("project")
		root.resolve("src").mkdir()
		link(root.resolve("src/external").toPath(), outside.toPath())

		assertTrue(FileUtils.delete(root))
		assertFalse(root.exists())
		assertEquals("keep me", source.readText())
	}

	@Test
	fun `deleting a symbolic link passed as the root preserves its target`() {
		val target = temporaryFolder.newFolder("target")
		val source = target.resolve("keep.txt").apply { writeText("keep me") }
		val shortcut = temporaryFolder.root.resolve("shortcut")
		link(shortcut.toPath(), target.toPath())

		assertTrue(FileUtils.delete(shortcut))
		assertFalse(Files.exists(shortcut.toPath(), NOFOLLOW_LINKS))
		assertEquals("keep me", source.readText())
	}

	@Test
	fun `deletes a dangling symbolic link even though the target is missing`() {
		val dangling = temporaryFolder.root.resolve("dangling")
		link(dangling.toPath(), temporaryFolder.root.resolve("missing").toPath())
		assertTrue(Files.isSymbolicLink(dangling.toPath()))

		assertTrue(FileUtils.delete(dangling))
		assertFalse(Files.exists(dangling.toPath(), NOFOLLOW_LINKS))
	}

	private fun link(path: Path, target: Path) {
		try {
			Files.createSymbolicLink(path, target)
		} catch (unsupported: UnsupportedOperationException) {
			assumeNoException("Symbolic links are unavailable", unsupported)
		} catch (denied: java.nio.file.AccessDeniedException) {
			assumeNoException("Symbolic links are not permitted", denied)
		}
	}
}
