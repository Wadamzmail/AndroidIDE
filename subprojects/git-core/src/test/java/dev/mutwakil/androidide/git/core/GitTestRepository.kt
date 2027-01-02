package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.LogQuery
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeCommand.FastForwardMode
import org.eclipse.jgit.util.SystemReader
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import java.io.File

/** A repository in a temporary directory, on the branch `main`, without commits. */
class GitTestRepository : ExternalResource() {
	private val folder = TemporaryFolder()

	lateinit var dir: File
	lateinit var repo: GitRepository

	override fun before() {
		// Not what is set on this computer
		SystemReader.getInstance().userConfig.clear()
		folder.create()
		dir = folder.newFolder("project")
		Git
			.init()
			.setDirectory(dir)
			.setInitialBranch("main")
			.call()
			.use {
				it.repository.config.apply {
					setString("user", null, "name", "Tester")
					setString("user", null, "email", "tester@example.com")
					save()
				}
			}
		repo = JGitRepository(dir)
	}

	override fun after() {
		repo.close()
		folder.delete()
	}

	fun newDirectory(name: String): File = folder.newFolder(name)

	fun file(path: String) = File(dir, path)

	/** Runs the `git` command here, and not in a repository that the environment names. */
	fun run(vararg arguments: String) {
		val process =
			ProcessBuilder("git", *arguments)
				.directory(dir)
				.redirectErrorStream(true)
				.apply { environment().keys.removeIf { it.startsWith("GIT_") } }
				.start()
		val output = process.inputStream.bufferedReader().readText()
		check(process.waitFor() == 0) { output }
	}

	fun write(
		path: String,
		text: String,
	) {
		file(path).apply { parentFile?.mkdirs() }.writeText(text)
	}

	/** Commits [files], from path to text, where null deletes the file. */
	suspend fun commit(
		message: String,
		vararg files: Pair<String, String?>,
	): GitCommit {
		for ((path, text) in files) if (text == null) file(path).delete() else write(path, text)
		return repo.workTree.commit(CommitRequest(message, files.map { it.first }, author = AUTHOR, allowUnsigned = true))
	}

	/** Merges a branch with a commit, also if none is needed. */
	fun merge(branch: String) {
		Git.open(dir).use {
			it
				.merge()
				.include(it.repository.findRef(branch))
				.setFastForward(FastForwardMode.NO_FF)
				.call()
		}
	}

	/** The subjects of the commits of the current branch, the newest first. */
	suspend fun subjects(): List<String> = repo.history.openLog(LogQuery(refs = listOf("HEAD"))).use { log -> log.next(100).map { it.commit.subject } }

	suspend fun paths(): Map<String, String> {
		val status = repo.getStatus()
		return (status.changes + status.untracked + status.conflicted).associate { it.path to it.type.name }
	}

	/** What the index has for a file, or null if it does not have it. */
	fun staged(path: String): String? =
		Git.open(dir).use { git ->
			git.repository
				.readDirCache()
				.getEntry(path)
				?.let { git.repository.open(it.objectId).bytes.decodeToString() }
		}

	companion object {
		val AUTHOR = GitAuthor("Tester", "tester@example.com")
	}
}
