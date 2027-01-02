package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.ChangeType as FileChangeType
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitOperationState
import org.eclipse.jgit.api.CheckoutCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand.ResetType
import org.eclipse.jgit.api.errors.PatchApplyException
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffEntry.ChangeType
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.ConfigConstants
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.patch.FileHeader
import org.eclipse.jgit.patch.Patch
import org.eclipse.jgit.revwalk.RevWalk
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import org.eclipse.jgit.treewalk.TreeWalk

/** The files on disk: committing them, taking changes back, and conflicts in them. */
class GitWorkTree internal constructor(
	repository: Repository,
) : GitComponent(repository) {
	suspend fun state(): GitOperationState = io { operationState() }

	internal suspend fun stop(): String? = io { rebaseStop() }

	/**
	 * Whether the conflicts are those of `git merge --squash`. Git only leaves its message, which can also be there from
	 * an earlier one. So HEAD must not have moved since, as it does with the commit that ends one, and the other side of
	 * the conflicts has to be that of the commit in the message.
	 */
	internal suspend fun hasConflictsOfSquash(): Boolean =
		io {
			val squashed = repository.readSquashCommitMsg()?.let(SQUASHED_COMMIT::find)?.let { ObjectId.fromString(it.groupValues[1]) }
			if (squashed == null || !repository.objectDatabase.has(squashed)) return@io false
			val written = File(repository.directory, Constants.SQUASH_MSG).lastModified()
			if (File(repository.directory, "${Constants.LOGS}/${Constants.HEAD}").lastModified() > written) return@io false
			val tree = RevWalk(repository).use { it.parseCommit(squashed).tree }
			val index = repository.readDirCache()
			val theirs =
				(0 until index.entryCount)
					.map(index::getEntry)
					.filter { it.stage == DirCacheEntry.STAGE_3 }
					.associate { it.pathString to it.objectId }
			fun idOf(path: String) = TreeWalk.forPath(repository, path, tree)?.use { it.getObjectId(0) }
			// A file whose name is that of a directory on the other side is called `name~branch`
			conflictingPaths().all { path ->
				val id = idOf(path)
				theirs[path] == id || (id == null && theirs[path] == idOf(path.substringBeforeLast('~')))
			}
		}

	/**
	 * Commits the files of the request as they are on disk, and no others, even if those are staged. A merge, a
	 * cherry-pick or a revert is only committed whole, so it is refused if more is staged than those.
	 */
	suspend fun commit(request: CommitRequest): GitCommit =
		io {
			// Not with what a patch wrote that is taken back
			whileAlone {
				request.expected?.let { expected ->
					val head = head()
					val needsSameCommit = request.amend || expected.branch == null
					if (head.branch != expected.branch || (needsSameCommit && head.commit != expected.commit)) throw GitException.HeadChanged()
				}
				if (!request.allowUnsigned && GitSystemConfig.asksForSignature(repository)) throw GitException.SignatureWanted()
				val conflicts = conflictingPaths()
				if (conflicts.isNotEmpty()) throw GitException.UnresolvedConflicts(conflicts)

				val state = operationState()
				val paths = request.paths.distinct()
				if (state != GitOperationState.NONE) {
					val others = stagedPaths() - paths.toSet()
					if (others.isNotEmpty()) throw GitException.MoreIsStaged(others.toList())
				}
				// The commit would not come after the last one, or the changes would go into that
				if (request.amend && state in CARRIED_ALONG) throw GitException.OperationUnfinished()
				stage(paths)

				val committer = identityOf(request.author)
				val command = git.commit().setMessage(request.message).setCommitter(committer)
				if (!request.amend) command.setAuthor(authorOfPickedCommit() ?: committer)
				command.setAmend(request.amend)
				command.setInsertChangeId(false)
				if (request.signOff) command.setMessage(withSignOff(request.message, committer))

				if (state == GitOperationState.NONE) {
					if (paths.isEmpty()) {
						if (!request.amend) throw GitException.NothingToCommit()
						return@io rewordHead(if (request.signOff) withSignOff(request.message, committer) else request.message, committer)
					}
					paths.forEach(command::setOnly)
				}
				command.setAllowEmpty(state != GitOperationState.NONE || request.amend)
				command.call().toGitCommit(false)
			}
		}

	private fun authorOfPickedCommit(): PersonIdent? {
		val picked = repository.readCherryPickHead() ?: return null
		return RevWalk(repository).use { it.parseCommit(picked).authorIdent }
	}

	/** Changes the message of the last commit, and leaves what is staged alone. */
	private fun rewordHead(
		message: String,
		committer: PersonIdent,
	): GitCommit = replaceHead(repository, message, committer).let { id -> RevWalk(repository).use { it.parseCommit(id).toGitCommit(false) } }

	private fun withSignOff(
		message: String,
		committer: PersonIdent,
	): String {
		val line = "Signed-off-by: ${committer.name} <${committer.emailAddress}>"
		if (message.lineSequence().any { it.trim() == line }) return message
		val hasTrailer = message.trimEnd().substringAfterLast('\n').matches(Regex("[A-Za-z-]+: .+"))
		return message.trimEnd() + (if (hasTrailer && '\n' in message.trimEnd()) "\n" else "\n\n") + line
	}

	/** Puts files into the index as they are on disk, and takes those out that are not there. */
	internal fun stage(paths: List<String>) {
		val (present, missing) = paths.partition { fileAt(it).let { file -> file.exists() || repository.fs.isSymLink(file) } }
		if (present.isNotEmpty()) git.add().also { command -> present.forEach(command::addFilepattern) }.call()
		if (missing.isNotEmpty()) git.rm().setCached(true).also { command -> missing.forEach(command::addFilepattern) }.call()
	}

	/**
	 * Takes the changes of files back to the last commit. New files stay on disk unless [deleteAdded], and are
	 * then not tracked.
	 */
	suspend fun rollback(
		changes: Collection<FileChange>,
		deleteAdded: Boolean = false,
	) {
		io {
			whileAlone {
				val tracked = changes.filter { it.type != FileChangeType.UNTRACKED }
				restoreToHead(tracked.flatMap { listOfNotNull(it.path, it.oldPath) }, deleteAdded)
			}
		}
	}

	/** Deletes files from the disk. */
	suspend fun delete(paths: Collection<String>) {
		io {
			whileAlone {
				for (path in paths) deleteFile(fileAt(path))
			}
		}
	}

	/** Adds files that are not tracked to the index, so that they show as new. */
	suspend fun add(paths: List<String>) {
		io { whileAlone { stage(paths) } }
	}

	/** Adds [paths] to the `.gitignore` of the repository, unless they are in it. */
	suspend fun ignore(paths: Collection<String>) {
		io {
			whileAlone {
				val file = File(rootDir, Constants.DOT_GIT_IGNORE)
				checkIsOwnFile(file)
				val content = if (file.exists()) file.readText() else ""
				val present = content.lineSequence().mapTo(HashSet()) { it.removeSuffix("\r").replace(TRAILING_SPACES, "") }
				val added = paths.map { "/" + escapeIgnorePattern(it) }.filter { it !in present }
				if (added.isEmpty()) return@io
				val separator = if (content.isEmpty() || content.endsWith("\n")) "" else "\n"
				file.appendText(separator + added.joinToString("\n", postfix = "\n"))
			}
		}
	}

	/** Refuses to write through a symbolic link, as that would change a file that is not one of the repository. */
	private fun checkIsOwnFile(file: File) {
		check(!isBehindLink(file) && !Files.isSymbolicLink(file.toPath())) { "${file.toRelativeString(rootDir)} leads out through a symbolic link" }
	}

	private fun escapeIgnorePattern(path: String) =
		path.replace(Regex("""[\\*?\[]""")) { "\\" + it.value }.let { if (it.endsWith(" ")) it.dropLast(1) + "\\ " else it }

	suspend fun conflicts(): List<String> = io { conflictingPaths() }

	/** Takes the version of one side for conflicting files whole, and marks them resolved. */
	suspend fun resolveWith(
		paths: Collection<String>,
		side: ConflictSide,
	) {
		io {
			whileAlone {
				val others = paths - conflictingPaths().toSet()
				require(others.isEmpty()) { "Not in conflict: ${others.joinToString()}" }
				val stage = if (side == ConflictSide.OURS) DirCacheEntry.STAGE_2 else DirCacheEntry.STAGE_3
				val index = repository.readDirCache()
				val chosen =
					(0 until index.entryCount)
						.map(index::getEntry)
						.filter { it.stage == stage }
						.associateBy { it.pathString }
				val (kept, deleted) = paths.partition { it in chosen }
				val (submodules, files) = kept.partition { chosen.getValue(it).fileMode == FileMode.GITLINK }
				checkNothingInTheWay(files, submodules = submodules)
				if (files.isNotEmpty()) {
					val from = if (side == ConflictSide.OURS) CheckoutCommand.Stage.OURS else CheckoutCommand.Stage.THEIRS
					git.checkout().setStage(from).addPaths(files).call()
				}
				// The chosen side deleted the file
				deleted.forEach { deleteWithEmptyParents(fileAt(it)) }
				// The directory of a submodule stays, so that staging it would keep it
				if (deleted.isNotEmpty()) git.rm().setCached(true).also { command -> deleted.forEach(command::addFilepattern) }.call()
				stage(files)
				if (submodules.isNotEmpty()) takeSubmodules(submodules.associateWith { chosen.getValue(it).objectId })
			}
		}
	}

	/** Gives submodules a commit in the index. Their directories stay as they are, as git leaves them too. */
	private fun takeSubmodules(commits: Map<String, ObjectId>) {
		for (path in commits.keys) {
			val file = fileAt(path)
			// The file of the other side
			if (!Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) deleteFile(file)
			file.mkdirs()
		}
		val index = repository.lockDirCache()
		try {
			val builder = index.builder()
			for (i in 0 until index.entryCount) index.getEntry(i).takeIf { it.pathString !in commits }?.let(builder::add)
			for ((path, commit) in commits) {
				builder.add(
					DirCacheEntry(path).apply {
						fileMode = FileMode.GITLINK
						setObjectId(commit)
					},
				)
			}
			check(builder.commit()) { "The index was not written" }
		} finally {
			index.unlock()
		}
	}

	/** Marks files as resolved, as they are on disk. */
	suspend fun markResolved(paths: Collection<String>) {
		io { whileAlone { stage(paths.toList()) } }
	}

	/** The bytes of a file as they are on disk, or null if there is none of its own there, as for a link. */
	suspend fun content(path: String): ByteArray? =
		io {
			val file = fileAt(path)
			when {
				isBehindLink(file) || Files.isSymbolicLink(file.toPath()) || !file.isFile -> null
				file.length() > GitHistory.MAX_FILE_SIZE -> throw GitException.FileTooLarge(path)
				else -> file.readBytes()
			}
		}

	/**
	 * Writes the merged text of a conflicting file, and marks it resolved. If [from] is given, the text was made
	 * from that, and nothing is written if the file has other contents by now. It can also have the merged text
	 * already, if it could not be staged the last time.
	 */
	suspend fun resolve(
		path: String,
		text: String,
		from: String? = null,
	) {
		io {
			whileAlone {
				val file = fileAt(path)
				if (from != null) {
					val isOwn = !isBehindLink(file) && !Files.isSymbolicLink(file.toPath()) && file.isFile
					// One of another size is not read, as it can be large by now
					val expected = listOf(from, text).map { it.encodeToByteArray() }.filter { isOwn && it.size.toLong() == file.length() }
					if (expected.isEmpty() || file.readBytes().let { current -> expected.none(current::contentEquals) }) throw GitException.FileChanged(path)
				}
				checkIsOwnFile(file)
				file.writeText(text)
				stage(listOf(path))
			}
		}
	}

	/** Gives a file on disk the content that it has in a commit, or deletes it if it is not there. */
	suspend fun restoreVersion(
		path: String,
		revision: String,
	) {
		io {
			whileAlone {
				val commit = resolveCommit(revision)
				if (existsIn(commit, path)) {
					if (modeIn(commit, path) == FileMode.GITLINK) throw GitException.IsSubmodule(path)
					checkNothingInTheWay(listOf(path))
					git
						.checkout()
						.setStartPoint(commit.name)
						.addPath(path)
						.call()
					resetInIndex(path)
				} else {
					deleteWithEmptyParents(fileAt(path))
				}
			}
		}
	}

	/** Applies a patch to the files on disk, whole or not at all. What is staged stays as it is. */
	suspend fun applyPatch(patch: ByteArray) {
		io {
			// If two overlap, the one that fails would take the other back
			whileAlone { applyNow(patch) }
		}
	}

	private fun applyNow(patch: ByteArray) {
		val headers = check(patch)
		val paths = headers.flatMapTo(LinkedHashSet()) { pathsOf(it) }
		val before = paths.associateWith { contentOf(fileAt(it)) }
		// On the disk as well, for if the app is stopped or the storage is full in the middle of this
		val backup = Files.createTempDirectory(repository.directory.toPath(), "patch-backup").toFile()
		try {
			for (path in before.filterValues { it != null }.keys) copy(fileAt(path), File(backup, path))
			withCopyOfIndex { it.apply().setPatch(patch.inputStream()).call() }
			if (canHaveLinks()) {
				headers.filter { it.changeType != ChangeType.DELETE && it.newMode == FileMode.SYMLINK }.forEach { makeLink(fileAt(it.newPath)) }
			}
		} catch (e: Throwable) {
			if (!restore(before, backup, e)) throw GitException.NotRestored(backup, e)
			deleteTree(backup)
			throw e
		}
		deleteTree(backup)
	}

	/**
	 * Gives the files back what they were [before], from the [backup]. What fails is added to [reason], and the
	 * others are still restored. Returns whether every file that was there is back.
	 */
	private fun restore(
		before: Map<String, Content?>,
		backup: File,
		reason: Throwable,
	): Boolean {
		fun attempt(action: () -> Unit) = runCatching(action).onFailure(reason::addSuppressed).isSuccess

		val changed =
			before.filter { (path, content) ->
				// One that cannot be read is restored too
				runCatching { contentOf(fileAt(path)) != content }.onFailure(reason::addSuppressed).getOrDefault(true)
			}
		// First what is in directories that are to be files again
		val added = changed.filterValues { it == null }.keys
		for (path in added.sortedByDescending { it.length }) attempt { deleteWithEmptyParents(fileAt(path)) }
		return (changed.keys - added)
			.map { path ->
				attempt {
					val file = fileAt(path)
					file.parentFile?.mkdirs()
					// This needs no space, and the file on disk is never half written
					Files.move(File(backup, path).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
				}
			}.all { it }
	}

	private fun pathsOf(header: FileHeader): Set<String> = setOf(header.oldPath, header.newPath) - DiffEntry.DEV_NULL

	/**
	 * Refuses what JGit does not: a patch without files, one that writes through a symbolic link, and one that
	 * deletes a file with another content than it expects.
	 */
	private fun check(bytes: ByteArray): List<FileHeader> {
		val patch = Patch().apply { parse(bytes, 0, bytes.size) }
		if (patch.files.isEmpty()) throw PatchApplyException("The patch has no files")
		for (header in patch.files) {
			pathsOf(header).firstOrNull { isBehindLink(fileAt(it)) }?.let { throw PatchApplyException("$it is behind a symbolic link") }
			if (header.changeType != ChangeType.DELETE) continue
			val file = fileAt(header.oldPath)
			if (contentOf(file)?.let { isDeletedBy(header, it.bytes) } != true) {
				throw PatchApplyException("${header.oldPath} is not the file that the patch deletes")
			}
		}
		return patch.files
	}

	private fun canHaveLinks() = repository.fs.supportsSymlinks() && repository.config.getBoolean(ConfigConstants.CONFIG_CORE_SECTION, ConfigConstants.CONFIG_KEY_SYMLINKS, true)

	/** JGit writes the target of a symbolic link into a file. */
	private fun makeLink(file: File) {
		if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return
		val target = file.readText()
		deleteFile(file)
		repository.fs.createSymLink(file, target)
	}

	private class Content(
		val bytes: ByteArray,
		val isLink: Boolean,
		val isExecutable: Boolean,
	) {
		override fun equals(other: Any?) =
			other is Content && isLink == other.isLink && isExecutable == other.isExecutable && bytes.contentEquals(other.bytes)

		override fun hashCode() = bytes.contentHashCode()
	}

	/** What is in a file or a link, or null if it is neither. */
	private fun contentOf(file: File): Content? {
		val path = file.toPath()
		return when {
			Files.isSymbolicLink(path) -> Content(Files.readSymbolicLink(path).toString().toByteArray(), isLink = true, isExecutable = false)
			Files.isRegularFile(path) -> Content(file.readBytes(), isLink = false, isExecutable = file.canExecute())
			else -> null
		}
	}

	private fun isDeletedBy(
		header: FileHeader,
		content: ByteArray,
	): Boolean {
		val id = header.oldId
		if (id != null && id.isComplete && id.toObjectId() == ObjectInserter.Formatter().idFor(Constants.OBJ_BLOB, content)) return true
		if (header.patchType != FileHeader.PatchType.UNIFIED) return false

		// The bytes one to one, whatever the encoding is
		val expected = StringBuilder()
		for (hunk in header.hunks) {
			val lines = String(hunk.buffer, hunk.startOffset, hunk.endOffset - hunk.startOffset, Charsets.ISO_8859_1).split("\n").drop(1)
			for (line in lines) {
				if (line.startsWith("-")) expected.append(line, 1, line.length).append("\n")
				if (line.startsWith("\\")) expected.setLength(expected.length - 1)
			}
		}
		return expected.toString().replace("\r\n", "\n") == content.toString(Charsets.ISO_8859_1).replace("\r\n", "\n")
	}

	/** Takes everything back to the last commit. */
	suspend fun discardAll() {
		io { whileAlone { git.reset().setMode(ResetType.HARD).call() } }
	}

	enum class ConflictSide { OURS, THEIRS }

	private companion object {
		/** Git keeps a space at the end of a pattern only after a backslash. */
		val TRAILING_SPACES = Regex("""(?<!\\)\s+$""")

		/** The first of those in the message of a squashed merge, which is the one that was merged. */
		val SQUASHED_COMMIT = Regex("""^commit ([0-9a-f]{40})""", RegexOption.MULTILINE)
	}
}

/** Throws if the [result] is that HEAD did not move away from [from]. JGit tells the same if it is locked and if it is elsewhere. */
internal fun checkMoved(
	repository: Repository,
	update: RefUpdate,
	result: RefUpdate.Result,
	from: ObjectId?,
) {
	if (result in MOVED) return
	if (repository.resolve(Constants.HEAD) != from) throw GitException.HistoryMoved()
	val cause = IOException("${update.ref.leaf.name}: $result")
	val lock = File(repository.directory, update.ref.leaf.name + Constants.LOCK_SUFFIX)
	throw if (result == RefUpdate.Result.LOCK_FAILURE) GitException.Locked(lock, cause) else cause
}

private val MOVED = setOf(RefUpdate.Result.NEW, RefUpdate.Result.FORCED, RefUpdate.Result.FAST_FORWARD, RefUpdate.Result.NO_CHANGE)

/** Replaces the last commit, which must be [expected] if that is given, with one that has another message, and nothing else changed. */
internal fun replaceHead(
	repository: Repository,
	message: String,
	committer: PersonIdent,
	expected: ObjectId? = null,
): ObjectId {
	val head = expected ?: repository.resolve(Constants.HEAD) ?: throw GitException.NothingToCommit()
	val old = RevWalk(repository).use { it.parseCommit(head) }
	val builder =
		CommitBuilder().apply {
			setTreeId(old.tree)
			setParentIds(old.parents.map { it.id })
			author = old.authorIdent
			this.committer = committer
			this.message = message
		}
	val id =
		repository.newObjectInserter().use { inserter ->
			inserter.insert(builder).also { inserter.flush() }
		}
	val update = repository.updateRef(Constants.HEAD)
	update.setNewObjectId(id)
	update.setExpectedOldObjectId(head)
	update.setRefLogMessage("commit (amend): ${message.lineSequence().first()}", false)
	val result = update.forceUpdate()
	checkMoved(repository, update, result, head)
	return id
}
