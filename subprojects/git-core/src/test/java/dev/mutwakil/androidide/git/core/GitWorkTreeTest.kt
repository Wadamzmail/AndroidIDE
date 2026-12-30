package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.util.SystemReader
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GitWorkTreeTest {
	@get:Rule
	val git = GitTestRepository()

	@Test
	fun `a repository is opened at its root, also if its data is elsewhere`() =
		runTest {
			git.commit("first", "a" to "1", "app/b" to "1")
			JGitRepository(git.file("app")).use { repo ->
				assertThat(repo.rootDir.canonicalFile).isEqualTo(git.dir.canonicalFile)
				assertThat(repo.getStatus().isClean).isTrue()
			}

			// As of a submodule
			git.run("init", "-q", "--separate-git-dir", git.newDirectory("data").path)
			assertThat(git.file(".git").isFile).isTrue()
			JGitRepository(git.file("app")).use { repo ->
				assertThat(repo.rootDir.canonicalFile).isEqualTo(git.dir.canonicalFile)
				assertThat(repo.getStatus().isClean).isTrue()
			}
		}

	@Test
	fun `only the chosen files are committed, also if others are staged`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1", "c" to "gone")
			git.write("a", "22")
			git.write("b", "22")
			git.file("c").delete()
			git.write("new", "1")
			git.repo.workTree.add(listOf("b"))

			git.repo.workTree.commit(CommitRequest("second", listOf("a", "c", "new")))

			assertThat(git.paths()).containsExactly("b", "MODIFIED")
			assertThat(git.staged("b")).isEqualTo("22")
			val changes = git.repo.history.changes(GitVersion.Commit("HEAD~1"), GitVersion.Commit("HEAD"))
			assertThat(changes.map { it.path to it.type }).containsExactly(
				"a" to ChangeType.MODIFIED,
				"c" to ChangeType.DELETED,
				"new" to ChangeType.ADDED,
			)
		}

	@Test
	fun `amending without files only changes the message`() =
		runTest {
			git.commit("first", "a" to "1")
			git.commit("secnod", "a" to "2")
			git.write("a", "staged")
			git.repo.workTree.add(listOf("a"))
			git.write("a", "on disk")

			git.repo.workTree.commit(CommitRequest("second", emptyList(), amend = true))

			assertThat(git.subjects()).containsExactly("second", "first").inOrder()
			assertThat(git.repo.history.content("a", GitVersion.Commit("HEAD"))!!.decodeToString()).isEqualTo("2")
			assertThat(git.paths()).containsExactly("a", "MODIFIED")
			assertThat(git.staged("a")).isEqualTo("staged")
		}

	@Test
	fun `amending adds the files to the last commit`() =
		runTest {
			git.commit("first", "a" to "1")
			git.commit("second", "a" to "2")
			git.write("b", "1")

			git.repo.workTree.commit(CommitRequest("second", listOf("b"), amend = true))

			assertThat(git.subjects()).containsExactly("second", "first").inOrder()
			assertThat(git.repo.history.changes(GitVersion.Commit("HEAD~1"), GitVersion.Commit("HEAD")).map { it.path })
				.containsExactly("a", "b")
		}

	@Test
	fun `a commit without files is refused`() =
		runTest {
			git.commit("first", "a" to "1")
			val error = runCatching { git.repo.workTree.commit(CommitRequest("none", emptyList())) }.exceptionOrNull()
			assertThat(error).isInstanceOf(GitException.NothingToCommit::class.java)
		}

	@Test
	fun `a sign-off is added once`() =
		runTest {
			git.write("a", "1")
			val first = git.repo.workTree.commit(CommitRequest("one", listOf("a"), signOff = true, author = GitTestRepository.AUTHOR))
			assertThat(first.message).isEqualTo("one\n\nSigned-off-by: Tester <tester@example.com>")

			val again =
				git.repo.workTree.commit(CommitRequest(first.message, emptyList(), amend = true, signOff = true, author = GitTestRepository.AUTHOR))
			assertThat(again.message).isEqualTo(first.message)
		}

	@Test
	fun `rolling back restores tracked files and keeps new ones on disk`() =
		runTest {
			git.commit("first", "a" to "1", "dir/b" to "1")
			git.write("a", "22")
			git.file("dir/b").delete()
			git.write("new", "1")
			git.write("other", "1")
			git.repo.workTree.add(listOf("a", "new"))

			git.repo.workTree.rollback(git.repo.getStatus().changes)

			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(git.file("dir/b").readText()).isEqualTo("1")
			assertThat(git.paths()).containsExactly("new", "UNTRACKED", "other", "UNTRACKED")
		}

	@Test
	fun `rolling back one file leaves the others`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1")
			git.write("a", "22")
			git.write("b", "22")

			git.repo.workTree.rollback(listOf(FileChange("a", ChangeType.MODIFIED)))

			assertThat(git.paths()).containsExactly("b", "MODIFIED")
		}

	@Test
	fun `rolling back before the first commit takes files out of the index`() =
		runTest {
			git.write("a", "1")
			git.repo.workTree.add(listOf("a"))
			git.repo.workTree.rollback(git.repo.getStatus().changes)
			assertThat(git.paths()).containsExactly("a", "UNTRACKED")
		}

	@Test
	fun `ignored paths are added once and escaped`() =
		runTest {
			git.write(".gitignore", "build")
			git.write("a[1].txt", "1")
			git.repo.workTree.ignore(listOf("a[1].txt"))
			git.repo.workTree.ignore(listOf("a[1].txt"))
			repeat(2) { git.repo.workTree.ignore(listOf("b ")) }

			assertThat(git.file(".gitignore").readLines()).containsExactly("build", "/a\\[1].txt", "/b\\ ").inOrder()
			assertThat(git.paths()).containsExactly(".gitignore", "UNTRACKED")
		}

	@Test
	fun `a patch of the local changes can be applied again`() =
		runTest {
			git.commit("first", "a" to "1\n2\n3\n")
			git.write("a", "1\ntwo\n3\n")
			git.write("new", "x\n")
			git.write("skipped", "x\n")
			val patch = git.repo.history.patch(GitVersion.Commit("HEAD"), GitVersion.WorkTree, listOf("a", "new"))
			git.repo.workTree.discardAll()
			git.file("new").delete()

			git.repo.workTree.applyPatch(patch)

			assertThat(git.file("a").readText()).isEqualTo("1\ntwo\n3\n")
			assertThat(git.file("new").readText()).isEqualTo("x\n")
			assertThat(patch.decodeToString()).doesNotContain("skipped")
		}

	@Test
	fun `files can be committed if the user's git config asks for signatures that cannot be made`() =
		runTest {
			val config = SystemReader.getInstance().userConfig
			// All tests in this process have the same one
			val before = config.toText()
			try {
				config.setString("gpg", null, "format", "x509")
				config.setBoolean("commit", null, "gpgsign", true)

				assertThat(git.commit("first", "a" to "1").subject).isEqualTo("first")
			} finally {
				config.fromText(before)
			}
		}

	@Test
	fun `a forced checkout overwrites files that are not tracked, and leaves no conflicts`() =
		runTest {
			git.commit("base", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "new" to "1\n", "a" to "theirs\n")
			git.repo.branches.checkout("main")
			git.write("new", "mine\n")
			git.write("a", "local change\n")

			assertThat(git.repo.branches.checkout("feature", CheckoutMode.SMART)).isEqualTo(GitResult.LocalChanges(listOf("new")))
			assertThat(git.file("a").readText()).isEqualTo("local change\n")

			assertThat(git.repo.branches.checkout("feature", CheckoutMode.FORCE)).isEqualTo(GitResult.Done)
			assertThat(git.paths()).isEmpty()
			assertThat(git.file("new").readText()).isEqualTo("1\n")
		}

	@Test
	fun `line ends that git converts are no changes, and come back with an old version`() =
		runTest {
			git.commit("first", ".gitattributes" to "*.bat text eol=crlf\n", "x.bat" to "a\r\nb\r\n")
			git.commit("second", "x.bat" to "a\r\nchanged\r\n")
			git.write("x.bat", "a\r\nchanged\r\nnew\r\n")

			val diff = git.repo.history.diff("x.bat", GitVersion.Commit("HEAD"), GitVersion.WorkTree)
			assertThat(diff.added to diff.removed).isEqualTo(1 to 0)

			git.repo.workTree.restoreVersion("x.bat", "HEAD~1")
			assertThat(git.file("x.bat").readText()).isEqualTo("a\r\nb\r\n")
			assertThat(git.paths()).containsExactly("x.bat", "MODIFIED")
			git.repo.workTree.restoreVersion("x.bat", "HEAD~1")
			git.commit("third", "added" to "1")
			git.repo.workTree.restoreVersion("added", "HEAD~1")
			assertThat(git.file("added").exists()).isFalse()
		}

	@Test
	fun `a repository that is locked says so`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write(".git/index.lock", "")

			val failure = runCatching { git.commit("second", "a" to "2 ") }.exceptionOrNull()

			assertThat((failure as GitException.Locked).file.name).isAnyOf("index", "index.lock")
		}

	@Test
	fun `deleting a link leaves what it leads to`() =
		runTest {
			git.commit("first", "a" to "1")
			val outside = git.newDirectory("outside")
			val precious = File(outside, "precious").apply { writeText("1") }
			for (name in listOf("staged", "untracked")) Files.createSymbolicLink(git.file(name).toPath(), outside.toPath())
			Files.createSymbolicLink(git.file("broken").toPath(), File("nowhere").toPath())
			git.repo.workTree.add(listOf("staged"))

			git.repo.workTree.rollback(listOf(FileChange("staged", ChangeType.ADDED)), deleteAdded = true)
			git.repo.workTree.delete(listOf("untracked", "broken"))

			assertThat(precious.readText()).isEqualTo("1")
			assertThat(git.dir.list()).asList().containsExactly(".git", "a")
		}

	@Test
	fun `the config of the repository cannot ask for signatures either, and keeps what it says`() =
		runTest {
			val config = git.file(".git/config")
			config.appendText("[commit]\n\tgpgsign = true\n[gpg]\n\tformat = ssh\n")

			assertThat(git.commit("first", "a" to "1").subject).isEqualTo("first")
			git.repo.branches.create("feature", startPoint = "main")
			git.repo.branches.createTag("v1", "HEAD", "message")
			assertThat(config.readText()).contains("gpgsign = true")
			assertThat(config.readText()).contains("format = ssh")
		}

	@Test
	fun `rolling back does not delete through a directory that became a link`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write("dir/file", "1")
			git.repo.workTree.add(listOf("dir/file"))
			val outside = git.newDirectory("outside")
			val precious = File(outside, "file").apply { writeText("1") }
			git.file("dir").deleteRecursively()
			Files.createSymbolicLink(git.file("dir").toPath(), outside.toPath())

			git.repo.workTree.rollback(listOf(FileChange("dir/file", ChangeType.ADDED)), deleteAdded = true)
			git.repo.workTree.delete(listOf("dir/file"))

			assertThat(precious.exists()).isTrue()
		}

	@Test
	fun `an old version of a file that was deleted since is not staged`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1")
			git.commit("second", "a" to null)

			git.repo.workTree.restoreVersion("a", "HEAD~1")

			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(git.paths()).containsExactly("a", "UNTRACKED")
		}

	@Test
	fun `a patch keeps content that is not text or not UTF-8`() =
		runTest {
			val binary = ByteArray(3000) { (it * 7 % 256).toByte() }
			val latin = byteArrayOf('1'.code.toByte(), '\n'.code.toByte(), 0xE9.toByte(), '\n'.code.toByte())
			git.commit("first", "binary" to "", "deleted" to "", "latin" to "")
			git.file("binary").writeBytes(binary)
			git.file("deleted").writeBytes(binary)
			git.file("latin").writeBytes(latin)
			git.repo.workTree.commit(CommitRequest("second", listOf("binary", "deleted", "latin")))
			val changed = binary.reversedArray()
			val changedLatin = latin + byteArrayOf(0xE8.toByte(), '\n'.code.toByte())
			git.file("binary").writeBytes(changed)
			git.file("added").writeBytes(changed)
			git.file("deleted").delete()
			git.file("latin").writeBytes(changedLatin)
			val patch = git.repo.history.patch(GitVersion.Commit("HEAD"), GitVersion.WorkTree)
			git.repo.workTree.discardAll()
			git.file("added").delete()

			git.repo.workTree.applyPatch(patch)

			assertThat(git.file("binary").readBytes()).isEqualTo(changed)
			assertThat(git.file("added").readBytes()).isEqualTo(changed)
			assertThat(git.file("deleted").exists()).isFalse()
			assertThat(git.file("latin").readBytes()).isEqualTo(changedLatin)
		}

	@Test
	fun `a patch deletes a file only if it is the one that it knows`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "no line end", "empty" to "")
			val head = GitVersion.Commit("HEAD")
			for (name in listOf("a", "b", "empty")) git.file(name).delete()
			val patch = git.repo.history.patch(head, GitVersion.WorkTree)
			val short = patch.decodeToString().replace(Regex("(?m)^index.*\n"), "").toByteArray()

			for (bytes in listOf(patch, short)) {
				git.repo.workTree.discardAll()
				git.write("a", "mine\n")
				assertThat(runCatching { git.repo.workTree.applyPatch(bytes) }.isFailure).isTrue()
				assertThat(git.file("a").readText()).isEqualTo("mine\n")
				assertThat(git.file("b").exists()).isTrue()

				git.write("a", "1\n")
				git.repo.workTree.applyPatch(bytes)
				assertThat(git.dir.list()).asList().containsExactly(".git")
			}
		}

	@Test
	fun `nothing is written through links that lead out`() =
		runTest {
			val outside = git.newDirectory("outside")
			for (name in listOf("file", "ignored")) File(outside, name).writeText("1\n")
			Files.createSymbolicLink(git.file("link").toPath(), outside.toPath())
			Files.createSymbolicLink(git.file(".gitignore").toPath(), File(outside, "ignored").toPath())
			Files.createSymbolicLink(git.file("direct").toPath(), File(outside, "file").toPath())
			val patch = "diff --git a/link/file b/link/file\n--- a/link/file\n+++ b/link/file\n@@ -1 +1 @@\n-1\n+2\n"

			assertThat(runCatching { git.repo.workTree.applyPatch(patch.toByteArray()) }.isFailure).isTrue()
			assertThat(runCatching { git.repo.workTree.ignore(listOf("a")) }.isFailure).isTrue()
			for (path in listOf("direct", "link/file")) {
				assertThat(runCatching { git.repo.workTree.resolve(path, "2") }.isFailure).isTrue()
			}

			for (name in listOf("file", "ignored")) assertThat(File(outside, name).readText()).isEqualTo("1\n")
		}

	@Test
	fun `a text that is no patch is refused`() =
		runTest {
			git.commit("first", "a" to "1")
			for (text in listOf("", "hello\n")) {
				assertThat(runCatching { git.repo.workTree.applyPatch(text.toByteArray()) }.isFailure).isTrue()
			}
		}

	@Test
	fun `taking a side leaves files alone that are not in conflict`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write("a", "mine")

			assertThat(runCatching { git.repo.workTree.resolveWith(listOf("a"), GitWorkTree.ConflictSide.OURS) }.isFailure).isTrue()

			assertThat(git.file("a").readText()).isEqualTo("mine")
			assertThat(git.paths()).containsExactly("a", "MODIFIED")
		}

	@Test
	fun `a patch has only the changed lines of a file whose line ends git converts`() =
		runTest {
			git.commit("first", ".gitattributes" to "*.bat text eol=crlf\n", "x.bat" to "a\r\nb\r\n", "same.bat" to "a\r\n")
			git.write("same.bat", "a\r\n")
			git.file("same.bat").setLastModified(1_000_000_000_000)
			git.write("x.bat", "a\r\nchanged\r\n")
			git.write("new.bat", "n\r\n")
			val head = GitVersion.Commit("HEAD")

			assertThat(git.repo.history.changes(head, GitVersion.WorkTree).map { it.path }).containsExactly("x.bat", "new.bat")
			val patch = git.repo.history.patch(head, GitVersion.WorkTree)
			assertThat(patch.decodeToString().lines().filter { it.startsWith("-") || it.startsWith("+") })
				.containsExactly("--- /dev/null", "+++ b/new.bat", "+n", "--- a/x.bat", "+++ b/x.bat", "-b", "+changed")
				.inOrder()

			git.repo.workTree.discardAll()
			git.file("new.bat").delete()
			git.repo.workTree.applyPatch(patch)
			assertThat(git.file("x.bat").readText()).isEqualTo("a\r\nchanged\r\n")
			assertThat(git.repo.history.patch(head, GitVersion.WorkTree)).isEqualTo(patch)
		}

	@Test
	fun `a patch makes symbolic links`() =
		runTest {
			git.commit("first", "a" to "1")
			Files.createSymbolicLink(git.file("changed").toPath(), File("a").toPath())
			git.repo.workTree.commit(CommitRequest("second", listOf("changed")))
			for ((name, target) in listOf("added" to "a", "changed" to "nowhere")) {
				git.file(name).delete()
				Files.createSymbolicLink(git.file(name).toPath(), File(target).toPath())
			}
			val patch = git.repo.history.patch(GitVersion.Commit("HEAD"), GitVersion.WorkTree)
			git.repo.workTree.discardAll()
			git.file("added").delete()

			git.repo.workTree.applyPatch(patch)

			assertThat(Files.readSymbolicLink(git.file("added").toPath()).toString()).isEqualTo("a")
			assertThat(Files.readSymbolicLink(git.file("changed").toPath()).toString()).isEqualTo("nowhere")

			git.repo.workTree.discardAll()
			git.file("added").delete()
			git.file(".git/config").appendText("[core]\n\tsymlinks = false\n")
			git.repo.workTree.applyPatch(patch)
			assertThat(Files.isSymbolicLink(git.file("added").toPath())).isFalse()
			assertThat(git.file("added").readText()).isEqualTo("a")
		}

	@Test
	fun `a submodule is gone from the index if the side that deleted it is taken`() =
		runTest {
			Git.init().setDirectory(git.file("sub")).call().use { sub ->
				fun commit(message: String) = sub.commit().setMessage(message).setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call()
				val ids = listOf("one", "two").map(::commit)
				Git.open(git.dir).use {
					it.repository.lockDirCache().apply {
						val builder = builder()
						for ((stage, id) in listOf(DirCacheEntry.STAGE_1 to ids[0], DirCacheEntry.STAGE_2 to ids[1])) {
							builder.add(
								DirCacheEntry("sub", stage).apply {
									fileMode = FileMode.GITLINK
									setObjectId(id)
								},
							)
						}
						builder.commit()
					}
				}
			}

			git.repo.workTree.resolveWith(listOf("sub"), GitWorkTree.ConflictSide.THEIRS)

			val entries = Git.open(git.dir).use { it.repository.readDirCache().entryCount }
			assertThat(entries).isEqualTo(0)
			assertThat(git.file("sub/.git").exists()).isTrue()
		}

	@Test
	fun `a patch is applied whole or not at all, and stages nothing`() =
		runTest {
			git.commit("first", "a" to "1\n", "b" to "1\n", "blocked" to "1\n")
			git.write("a", "changed\n")
			git.write("b", "changed\n")
			git.write("dir/new", "1\n")
			val patch = git.repo.history.patch(GitVersion.Commit("HEAD"), GitVersion.WorkTree).decodeToString()
			git.repo.workTree.discardAll()
			git.file("dir").deleteRecursively()

			git.write("b", "mine\n")
			val inTheWay = patch.replace("dir/new", "blocked/new").replace("+++ b/b\n@@ -1 +1 @@\n-1", "+++ b/b\n@@ -1 +1 @@\n-mine")
			for (bytes in listOf(patch, inTheWay)) {
				assertThat(runCatching { git.repo.workTree.applyPatch(bytes.toByteArray()) }.isFailure).isTrue()
				assertThat(listOf("a", "b", "blocked").map { git.file(it).readText() }).containsExactly("1\n", "mine\n", "1\n").inOrder()
				assertThat(git.file("dir").exists()).isFalse()
				assertThat(git.file(".git").list().orEmpty().filter { "patch" in it || "copied" in it || it.endsWith(".lock") }).isEmpty()
			}

			git.write("b", "1\n")
			git.repo.workTree.applyPatch(patch.toByteArray())
			assertThat(git.file("a").readText()).isEqualTo("changed\n")
			assertThat(git.staged("a")).isEqualTo("1\n")
			assertThat(git.staged("dir/new")).isNull()
		}

	@Test
	fun `a commit without the signature that the git config asks for has to be allowed`() =
		runTest {
			git.file(".git/config").appendText("[commit]\n\tgpgsign\n")
			git.write("a", "1")

			val failure = runCatching { git.repo.workTree.commit(CommitRequest("first", listOf("a"))) }.exceptionOrNull()
			assertThat(failure).isInstanceOf(GitException.SignatureWanted::class.java)
			assertThat(git.staged("a")).isNull()
			// Elsewhere it is still asked for
			Git.open(git.dir).use { assertThat(it.repository.config.getBoolean("commit", "gpgsign", false)).isTrue() }

			git.repo.workTree.commit(CommitRequest("first", listOf("a"), allowUnsigned = true))
			assertThat(git.subjects()).containsExactly("first")
		}

	@Test
	fun `a refused patch gives back a file that it made a directory of`() =
		runTest {
			git.commit("first", "a" to "1\n", "z" to "1\n")
			git.write("a", "mine\n")
			val patch =
				"diff --git a/a b/a\ndeleted file mode 100644\n--- a/a\n+++ /dev/null\n@@ -1 +0,0 @@\n-mine\n" +
					"diff --git a/a/b b/a/b\nnew file mode 100644\n--- /dev/null\n+++ b/a/b\n@@ -0,0 +1 @@\n+new\n" +
					"diff --git a/z b/z\n--- a/z\n+++ b/z\n@@ -1 +1 @@\n-other\n+new\n"

			val failure = runCatching { git.repo.workTree.applyPatch(patch.toByteArray()) }.exceptionOrNull()

			assertThat(failure!!.suppressed).isEmpty()
			assertThat(git.file("a").readText()).isEqualTo("mine\n")
			assertThat(git.file("z").readText()).isEqualTo("1\n")
		}

	@Test
	fun `a refused patch gives back links and files that can be run`() =
		runTest {
			val outside = git.newDirectory("outside")
			val precious = File(outside, "precious").apply { writeText("1") }
			git.commit("first", "run" to "1\n", "link" to "1\n", "dir/file" to "1\n", "z" to "1\n")
			git.write("run", "mine\n")
			git.write("dir/file", "mine\n")
			git.file("run").setExecutable(true)
			git.file("link").delete()
			Files.createSymbolicLink(git.file("link").toPath(), outside.toPath())

			fun deletion(
				path: String,
				line: String,
			) = "diff --git a/$path b/$path\ndeleted file mode 100644\n--- a/$path\n+++ /dev/null\n@@ -1 +0,0 @@\n-$line\n"
			val link = deletion("link", outside.path) + "\\ No newline at end of file\n"
			val patch =
				deletion("run", "mine") + deletion("dir/file", "mine") + link +
					"diff --git a/z b/z\n--- a/z\n+++ b/z\n@@ -1 +1 @@\n-other\n+new\n"

			val failure = runCatching { git.repo.workTree.applyPatch(patch.toByteArray()) }.exceptionOrNull()

			assertThat(failure!!.suppressed).isEmpty()
			assertThat(git.file("run").readText()).isEqualTo("mine\n")
			assertThat(git.file("run").canExecute()).isTrue()
			assertThat(git.file("dir/file").readText()).isEqualTo("mine\n")
			assertThat(Files.readSymbolicLink(git.file("link").toPath())).isEqualTo(outside.toPath())
			assertThat(precious.readText()).isEqualTo("1")
			assertThat(git.file(".git").list().orEmpty().filter { "patch" in it || "copied" in it }).isEmpty()

			git.repo.workTree.applyPatch(link.toByteArray())
			assertThat(git.file("link").exists()).isFalse()
			assertThat(precious.readText()).isEqualTo("1")
		}

	@Test
	fun `a patch does not replace a file that it wants to add`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("new", "mine\n")
			val patch = "diff --git a/new b/new\nnew file mode 100644\n--- /dev/null\n+++ b/new\n@@ -0,0 +1 @@\n+theirs\n"

			assertThat(runCatching { git.repo.workTree.applyPatch(patch.toByteArray()) }.isFailure).isTrue()

			assertThat(git.file("new").readText()).isEqualTo("mine\n")
		}

	@Test
	fun `a cherry-pick is not committed with more than the chosen files`() =
		runTest {
			git.commit("first", "a" to "1", "b" to "1")
			git.repo.branches.create("feature")
			val picked = git.commit("theirs", "a" to "theirs").hash
			git.repo.branches.checkout("main")
			git.commit("ours", "a" to "ours")
			Git.open(git.dir).use { it.cherryPick().include(ObjectId.fromString(picked)).call() }
			// What was chosen is not of a link that took the place of the file
			git.file("a").delete()
			Files.createSymbolicLink(git.file("a").toPath(), git.file("b").toPath())
			assertThat(runCatching { git.repo.workTree.resolve("a", "both", from = "1") }.exceptionOrNull()).isInstanceOf(GitException.FileChanged::class.java)
			assertThat(git.file("b").readText()).isEqualTo("1")
			git.file("a").delete()
			git.repo.workTree.resolve("a", "both")
			git.write("b", "other")
			git.repo.workTree.add(listOf("b"))

			val failure = runCatching { git.repo.workTree.commit(CommitRequest("picked", listOf("a"))) }.exceptionOrNull()
			assertThat((failure as GitException.MoreIsStaged).paths).containsExactly("b")

			git.repo.workTree.commit(CommitRequest("picked", listOf("a", "b")))
			assertThat(git.paths()).isEmpty()
		}

	@Test
	fun `paths that lead out of the work tree are refused`() =
		runTest {
			git.commit("first", "a" to "1")
			val outside = File(git.dir.parentFile, "precious").apply { writeText("1") }

			for (path in listOf("../precious", "a/../../precious", outside.path, ".git/config", "./.git/config", ".//.git/config")) {
				assertThat(runCatching { git.repo.workTree.delete(listOf(path)) }.isFailure).isTrue()
				assertThat(runCatching { git.repo.workTree.resolve(path, "2") }.isFailure).isTrue()
			}

			assertThat(outside.readText()).isEqualTo("1")
		}

	@Test
	fun `rolling back does not delete new files that are where the old one was`() =
		runTest {
			git.commit("first", "a" to "1", "dir/b" to "1")
			git.file("a").delete()
			git.write("a/new", "mine")
			git.write("a/staged", "mine")
			git.file("dir").deleteRecursively()
			git.write("dir", "mine")
			git.repo.workTree.add(listOf("a/staged"))
			val changes = listOf(FileChange("a", ChangeType.DELETED), FileChange("a/staged", ChangeType.ADDED))

			for (deleteAdded in listOf(false, true)) {
				val failure = runCatching { git.repo.workTree.rollback(changes, deleteAdded) }.exceptionOrNull() as GitException.FilesInTheWay
				assertThat(failure.paths).containsExactlyElementsIn(listOf("a/new") + if (deleteAdded) emptyList() else listOf("a/staged"))
			}
			val above = runCatching { git.repo.workTree.rollback(listOf(FileChange("dir/b", ChangeType.DELETED))) }.exceptionOrNull()
			assertThat((above as GitException.FilesInTheWay).paths).containsExactly("dir")
			for (path in listOf("a", "dir/b")) {
				assertThat(runCatching { git.repo.workTree.restoreVersion(path, "HEAD") }.exceptionOrNull()).isInstanceOf(GitException.FilesInTheWay::class.java)
			}
			assertThat(listOf("a/new", "a/staged", "dir").map { git.file(it).readText() }.distinct()).containsExactly("mine")
			assertThat(git.staged("a/staged")).isEqualTo("mine")

			git.file("a/new").delete()
			git.repo.workTree.rollback(changes, deleteAdded = true)
			assertThat(git.file("a").readText()).isEqualTo("1")
		}

	@Test
	fun `modes that the config does not trust are no changes`() =
		runTest {
			git.commit("first", "run" to "1\n", "plain" to "1\n")
			git.file("run").setExecutable(true)
			Files.createSymbolicLink(git.file("link").toPath(), File("plain").toPath())
			git.repo.workTree.commit(CommitRequest("second", listOf("run", "link")))
			val config = git.file(".git/config")
			val before = config.readText()
			val head = GitVersion.Commit("HEAD")

			git.file("run").setExecutable(false)
			git.file("plain").setExecutable(true)
			git.file("link").delete()
			git.write("link", "plain")
			assertThat(git.repo.history.changes(head, GitVersion.WorkTree).map { it.path }.toSet()).containsExactly("run", "plain", "link")

			config.writeText(before + "[core]\n\tfilemode = false\n\tsymlinks = false\n")
			JGitRepository(git.dir).use { repo ->
				assertThat(repo.history.changes(head, GitVersion.WorkTree)).isEmpty()
				assertThat(repo.history.patch(head, GitVersion.WorkTree)).isEmpty()

				git.write("run", "2\n")
				val patch = repo.history.patch(head, GitVersion.WorkTree).decodeToString()
				assertThat(patch).contains("100755")
				assertThat(patch).doesNotContain("100644")
			}
		}

	@Test
	fun `a patch waits for an operation that has changes stashed`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("a", "2\n")
			val patch = git.repo.history.patch(GitVersion.Commit("HEAD"), GitVersion.WorkTree)
			git.repo.workTree.discardAll()

			JGitRepository(git.dir).use { other ->
				git.repo.stashes.around {
					val applied = withContext(Dispatchers.Default) { withTimeoutOrNull(300) { other.workTree.applyPatch(patch) } }
					assertThat(applied).isNull()
					GitResult.Done
				}
				assertThat(git.file("a").readText()).isEqualTo("1\n")
				other.workTree.applyPatch(patch)
			}
			assertThat(git.file("a").readText()).isEqualTo("2\n")
		}

	@Test
	fun `a tag without the signature that the git config asks for has to be allowed`() =
		runTest {
			git.file(".git/config").appendText("[tag]\n\tgpgsign = true\n")
			git.commit("first", "a" to "1")

			val failure = runCatching { git.repo.branches.createTag("v1", "HEAD", "message") }.exceptionOrNull()
			assertThat(failure).isInstanceOf(GitException.SignatureWanted::class.java)
			assertThat(git.repo.branches.tags()).isEmpty()

			// Such a tag cannot have one
			git.repo.branches.createTag("light", "HEAD")
			git.repo.branches.createTag("v1", "HEAD", "message", allowUnsigned = true)
			assertThat(git.repo.branches.tags().map { it.name }).containsExactly("light", "v1")
		}

	@Test
	fun `taking the file of a conflict with a submodule does not delete what is in the submodule`() =
		runTest {
			git.commit("first", "a" to "file\n")
			git.write("sub/new", "mine\n")
			Git.open(git.dir).use {
				val file = it.repository.resolve("HEAD:a")
				it.repository.lockDirCache().apply {
					val builder = builder()
					for ((stage, mode) in listOf(DirCacheEntry.STAGE_2 to FileMode.GITLINK, DirCacheEntry.STAGE_3 to FileMode.REGULAR_FILE)) {
						builder.add(
							DirCacheEntry("sub", stage).apply {
								fileMode = mode
								setObjectId(file)
							},
						)
					}
					builder.commit()
				}
			}

			val failure = runCatching { git.repo.workTree.resolveWith(listOf("sub"), GitWorkTree.ConflictSide.THEIRS) }.exceptionOrNull()

			assertThat((failure as GitException.FilesInTheWay).paths).containsExactly("sub/new")
			assertThat(git.file("sub/new").readText()).isEqualTo("mine\n")

			git.file("sub").deleteRecursively()
			git.repo.workTree.resolveWith(listOf("sub"), GitWorkTree.ConflictSide.THEIRS)
			assertThat(git.file("sub").readText()).isEqualTo("file\n")
		}

	@Test
	fun `taking the submodule of a conflict with a file leaves what is in the submodule`() =
		runTest {
			git.commit("first", "a" to "file\n")
			git.write("sub/new", "mine\n")
			Git.open(git.dir).use {
				val file = it.repository.resolve("HEAD:a")
				it.repository.lockDirCache().apply {
					val builder = builder()
					val stages =
						listOf(
							DirCacheEntry.STAGE_1 to FileMode.REGULAR_FILE,
							DirCacheEntry.STAGE_2 to FileMode.GITLINK,
							DirCacheEntry.STAGE_3 to FileMode.REGULAR_FILE,
						)
					for ((stage, mode) in stages) {
						builder.add(
							DirCacheEntry("sub", stage).apply {
								fileMode = mode
								setObjectId(file)
							},
						)
					}
					builder.commit()
				}
			}

			git.repo.workTree.resolveWith(listOf("sub"), GitWorkTree.ConflictSide.OURS)

			submoduleInIndex()
			assertThat(git.file("sub/new").readText()).isEqualTo("mine\n")
		}

	/** Commits a submodule with two commits, of which the second is checked out. Returns their hashes. */
	private suspend fun commitSubmodule(): List<String> =
		Git.init().setDirectory(git.file("sub")).call().use { sub ->
			fun commit(message: String) = sub.commit().setMessage(message).setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call().name
			val first = commit("one")
			git.repo.workTree.commit(CommitRequest("submodule", listOf("sub"), author = GitTestRepository.AUTHOR))
			git.write("sub/new", "mine\n")
			listOf(first, commit("two"))
		}

	private fun submoduleInIndex(): String =
		Git.open(git.dir).use {
			val entry = it.repository.readDirCache().getEntry("sub")
			assertThat(entry.stage to entry.fileMode).isEqualTo(0 to FileMode.GITLINK)
			entry.objectId.name
		}

	@Test
	fun `rolling back a submodule with files leaves its directory alone`() =
		runTest {
			git.commit("first", "a" to "1")
			val (first, second) = commitSubmodule()
			git.write("a", "2")
			git.repo.workTree.add(listOf("sub"))
			assertThat(submoduleInIndex()).isEqualTo(second)

			git.repo.workTree.rollback(listOf(FileChange("sub", ChangeType.MODIFIED), FileChange("a", ChangeType.MODIFIED)))

			assertThat(git.file("a").readText()).isEqualTo("1")
			assertThat(submoduleInIndex()).isEqualTo(first)
			assertThat(git.file("sub/new").readText()).isEqualTo("mine\n")
			val failure = runCatching { git.repo.workTree.restoreVersion("sub", "HEAD") }.exceptionOrNull()
			assertThat(failure).isInstanceOf(GitException.IsSubmodule::class.java)
			assertThat(git.file("sub/new").exists()).isTrue()
		}

	@Test
	fun `taking the submodule of a conflict stages the commit of that side`() =
		runTest {
			git.commit("first", "a" to "1")
			val hashes = commitSubmodule()
			Git.open(git.dir).use {
				it.repository.lockDirCache().apply {
					val builder = builder()
					builder.add(getEntry("a"))
					for ((i, stage) in listOf(DirCacheEntry.STAGE_2, DirCacheEntry.STAGE_3).withIndex()) {
						builder.add(
							DirCacheEntry("sub", stage).apply {
								fileMode = FileMode.GITLINK
								setObjectId(ObjectId.fromString(hashes[i]))
							},
						)
					}
					builder.commit()
				}
			}

			git.repo.workTree.resolveWith(listOf("sub"), GitWorkTree.ConflictSide.OURS)

			// The other one is checked out in the directory
			assertThat(submoduleInIndex()).isEqualTo(hashes[0])
			assertThat(git.staged("a")).isEqualTo("1")
			assertThat(git.file("sub/new").readText()).isEqualTo("mine\n")
		}

	@Test
	fun `a merge that is resolved is neither amended nor stashed`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.repo.branches.create("feature")
			git.commit("theirs", "a" to "2\n")
			git.repo.branches.checkout("main")
			val ours = git.commit("ours", "a" to "3\n").hash
			git.merge("feature")
			git.repo.workTree.resolve("a", "4\n")

			for (action in listOf(
				suspend { git.repo.workTree.commit(CommitRequest("amended", listOf("a"), amend = true)).let {} },
				suspend { git.repo.workTree.commit(CommitRequest("reworded", emptyList(), amend = true)).let {} },
				suspend { git.repo.stashes.create().let {} },
			)) {
				assertThat(runCatching { action() }.exceptionOrNull()).isNotNull()
				assertThat(git.repo.getStatus().state).isEqualTo(GitOperationState.MERGING)
				assertThat(git.staged("a")).isEqualTo("4\n")
				assertThat(git.repo.history.commit("HEAD").hash).isEqualTo(ours)
			}

			val merged = git.repo.workTree.commit(CommitRequest("merged", listOf("a")))
			assertThat(merged.parentHashes).hasSize(2)
			assertThat(merged.parentHashes.first()).isEqualTo(ours)
		}

	@Test
	fun `a commit waits for a patch or a checkout`() =
		runTest {
			git.commit("first", "a" to "1\n")
			git.write("b", "2\n")

			JGitRepository(git.dir).use { other ->
				git.repo.stashes.around {
					for (action in listOf(suspend { other.workTree.commit(CommitRequest("second", listOf("b"))).let {} }, suspend { other.workTree.add(listOf("b")) })) {
						assertThat(withContext(Dispatchers.Default) { withTimeoutOrNull(200) { action() } }).isNull()
					}
					GitResult.Done
				}
			}

			assertThat(git.subjects()).containsExactly("first")
			assertThat(git.staged("b")).isNull()
		}

	@Test
	fun `the directory of a submodule is not made through links that lead out`() =
		runTest {
			Git.init().setDirectory(git.file("dir/in/sub")).call().use { sub ->
				sub.commit().setMessage("one").setAuthor("T", "t@t").setCommitter("T", "t@t").setAllowEmpty(true).call()
			}
			git.repo.workTree.commit(CommitRequest("submodule", listOf("dir/in/sub"), author = GitTestRepository.AUTHOR))
			val outside = git.newDirectory("outside")
			val further = git.newDirectory("further")
			git.file("dir").deleteRecursively()
			Files.createSymbolicLink(git.file("dir").toPath(), outside.toPath())
			// One that is to be deleted does not hide the one above it, behind which nothing is deleted
			Files.createSymbolicLink(File(outside, "in").toPath(), further.toPath())
			val changes = listOf(FileChange("dir/in/sub", ChangeType.DELETED), FileChange("dir/in", ChangeType.ADDED))

			for (some in listOf(changes, changes.take(1))) {
				val failure = runCatching { git.repo.workTree.rollback(some, deleteAdded = true) }.exceptionOrNull()
				assertThat((failure as GitException.FilesInTheWay).paths).containsExactly("dir")
			}

			assertThat(outside.list()).asList().containsExactly("in")
			assertThat(further.list()).isEmpty()
		}

	@Test
	fun `a directory in a repository opens the whole repository`() =
		runTest {
			git.commit("first", "app/a" to "1")
			JGitRepository(git.file("app")).use { repo ->
				assertThat(repo.rootDir).isEqualTo(git.dir)
				assertThat(repo.getStatus().isClean).isTrue()
			}
		}
}
