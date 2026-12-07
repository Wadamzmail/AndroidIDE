package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JGitRepositoryRenameTest {
	@get:Rule
	val temporaryFolder = TemporaryFolder()

	@Test
	fun `reports one unstaged case only rename then stages it by its new path`() = withRepository { root, repo ->
		val old = root.resolve("Readme.md")
		val renamed = root.resolve("README.md")
		move(old, renamed)

		val unstaged = repo.getStatus()
		val change = FileChange(path = "README.md", type = ChangeType.RENAMED, oldPath = "Readme.md")
		assertFalse(unstaged.isClean)
		assertEquals(listOf(change), unstaged.unstaged)
		assertTrue(unstaged.untracked.isEmpty())
		assertTrue(unstaged.staged.isEmpty())

		repo.stageFiles(listOf(renamed))

		val staged = repo.getStatus()
		assertEquals(listOf(change), staged.staged)
		assertTrue(staged.unstaged.isEmpty())
		assertTrue(staged.untracked.isEmpty())
		assertEquals("readme contents", renamed.readText())
	}

	@Test
	fun `updates all index entries for a case only directory rename and preserves neighboring paths`() =
		withRepository { root, repo ->
			val old = root.resolve("docs")
			val renamed = root.resolve("Docs")
			move(old, renamed)

			assertTrue(repo.renamePath(old, renamed))

			val status = repo.getStatus()
			assertEquals(
				setOf(
					FileChange("Docs/guide.md", ChangeType.RENAMED, "docs/guide.md"),
					FileChange("Docs/nested/example.txt", ChangeType.RENAMED, "docs/nested/example.txt"),
				),
				status.staged.toSet(),
			)
			assertTrue(status.unstaged.isEmpty())
			assertTrue(status.untracked.isEmpty())
			assertEquals("guide", renamed.resolve("guide.md").readText())
			assertEquals("example", renamed.resolve("nested/example.txt").readText())
			assertEquals("neighbor", root.resolve("docs-old/notes.txt").readText())
		}

	@Test
	fun `refuses identical outside and untracked source paths without altering status`() = withRepository { root, repo ->
		val tracked = root.resolve("Readme.md")
		assertFalse(repo.renamePath(tracked, tracked))
		assertFalse(repo.renamePath(tracked, temporaryFolder.root.resolve("outside.md")))
		assertFalse(repo.renamePath(root.resolve("not-tracked"), root.resolve("renamed")))
		assertTrue(repo.getStatus().isClean)
	}

	@Test
	fun `keeps unrelated missing and untracked files as separate changes`() = withRepository { root, repo ->
		assertTrue(root.resolve("Readme.md").delete())
		root.resolve("different.md").writeText("new")

		val status = repo.getStatus()
		assertEquals(listOf(FileChange("Readme.md", ChangeType.DELETED)), status.unstaged)
		assertEquals(listOf(FileChange("different.md", ChangeType.UNTRACKED)), status.untracked)
		assertTrue(status.staged.isEmpty())
	}

	@Test
	fun `watermark defaults to enabled and persists per repository`() {
		val first = initRepository("first")
		val second = initRepository("second")
		runBlocking {
			JGitRepository(first).use { repo ->
				assertEquals(first.resolve(".git").canonicalFile, repo.gitDir.canonicalFile)
				assertTrue(repo.isCommitWatermarkEnabled())
				repo.setCommitWatermarkEnabled(false)
			}
			JGitRepository(first).use { repo ->
				assertFalse(repo.isCommitWatermarkEnabled())
				repo.setCommitWatermarkEnabled(true)
			}
			JGitRepository(first).use { assertTrue(it.isCommitWatermarkEnabled()) }
			JGitRepository(second).use { assertTrue(it.isCommitWatermarkEnabled()) }
		}
	}

	private fun withRepository(block: suspend (File, JGitRepository) -> Unit) {
		val root = initRepository("repository")
		runBlocking { JGitRepository(root).use { block(root, it) } }
	}

	private fun initRepository(name: String): File {
		val root = temporaryFolder.newFolder(name)
		Git.init().setDirectory(root).call().use { git ->
			git.repository.config.apply {
				setBoolean("core", null, "ignorecase", false)
				save()
			}
			mapOf(
				"Readme.md" to "readme contents",
				"docs/guide.md" to "guide",
				"docs/nested/example.txt" to "example",
				"docs-old/notes.txt" to "neighbor",
			).forEach { (path, contents) ->
				root.resolve(path).apply { parentFile.mkdirs(); writeText(contents) }
			}
			git.add().addFilepattern(".").call()
			git.commit()
				.setAuthor("Test", "test@example.com")
				.setCommitter("Test", "test@example.com")
				.setMessage("Initial files")
				.call()
		}
		return root
	}

	private fun move(old: File, new: File) {
		val temporary = old.parentFile.resolve("rename-intermediate")
		assertTrue(old.renameTo(temporary))
		assertTrue(temporary.renameTo(new))
	}
}
