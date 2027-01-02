package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitBranch
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitTag
import kotlinx.coroutines.ensureActive
import org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode
import org.eclipse.jgit.api.ResetCommand.ResetType
import org.eclipse.jgit.api.errors.CheckoutConflictException
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.lib.BranchConfig
import org.eclipse.jgit.lib.BranchTrackingStatus
import org.eclipse.jgit.lib.ConfigConstants
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.StoredConfig
import org.eclipse.jgit.revwalk.RevTag
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.NameConflictTreeWalk
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.treewalk.filter.PathFilterGroup
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Branches and tags. */
class GitBranches internal constructor(
	repository: Repository,
	private val stashes: GitStashes,
) : GitComponent(repository) {
	companion object {
		private val CHECKOUT_REFLOG = Regex("checkout: moving from (\\S+) to (\\S+)")
	}

	/** The checked out branch, or null if there is none, as on a commit or a tag. */
	suspend fun current(): GitBranch? =
		io {
			val head = repository.fullBranch ?: return@io null
			if (ObjectId.isId(head)) return@io null
			branchOf(head, head)
		}

	/** All branches, those of remotes too. */
	suspend fun list(): List<GitBranch> =
		io {
			val current = repository.fullBranch
			val database = repository.refDatabase
			(database.getRefsByPrefix(Constants.R_HEADS) + database.getRefsByPrefix(Constants.R_REMOTES))
				.filterNot { it.isSymbolic || isRemoteHead(it.name) }
				.map {
					ensureActive()
					branchOf(it.name, current)
				}
		}

	/** Whether it is the default branch of a remote, as `refs/remotes/origin/HEAD`, and not a branch itself. */
	private fun isRemoteHead(fullName: String) =
		fullName.startsWith(Constants.R_REMOTES) && fullName.removePrefix(Constants.R_REMOTES).substringAfter('/') == Constants.HEAD

	private fun branchOf(
		fullName: String,
		current: String?,
	): GitBranch {
		val name = Repository.shortenRefName(fullName)
		if (fullName.startsWith(Constants.R_REMOTES)) {
			return GitBranch(
				name = name,
				fullName = fullName,
				isCurrent = false,
				isRemote = true,
				remoteName = repository.getRemoteName(fullName) ?: name.substringBefore('/'),
			)
		}
		val tracking = BranchConfig(repository.config, name).trackingBranch?.takeIf { repository.exactRef(it) != null }
		val status = if (tracking == null) null else BranchTrackingStatus.of(repository, name)
		return GitBranch(
			name = name,
			fullName = fullName,
			isCurrent = fullName == current,
			isRemote = false,
			upstream = tracking?.let(Repository::shortenRefName),
			ahead = status?.aheadCount ?: 0,
			behind = status?.behindCount ?: 0,
		)
	}

	/** The names of the local branches that were checked out last, the newest first, without the current one. */
	suspend fun recent(limit: Int = 5): List<String> =
		io {
			val reader = repository.getReflogReader(Constants.HEAD) ?: return@io emptyList()
			reader
				.getReverseEntries(200)
				.asSequence()
				.mapNotNull { CHECKOUT_REFLOG.find(it.comment.orEmpty()) }
				.flatMap { sequenceOf(it.groupValues[2], it.groupValues[1]) }
				.map { it.removePrefix(Constants.R_HEADS) }
				.distinct()
				.filter { it != repository.branch && repository.exactRef(Constants.R_HEADS + it) != null }
				.take(limit)
				.toList()
		}

	/**
	 * Checks out a branch, a tag or a commit. For a remote branch, that is the local branch that tracks it,
	 * which is created if there is none.
	 *
	 * @param discard With [CheckoutMode.FORCE], the only files whose changes are lost, if they are in the way. It is
	 * refused if others are. Without this, all local changes are lost, as with `git checkout --force`.
	 */
	suspend fun checkout(
		name: String,
		mode: CheckoutMode = CheckoutMode.SAFE,
		discard: Collection<String>? = null,
	): GitResult = checkout(mode, discard) { targetOf(name) }

	/** Creates a branch at [startPoint], or at the last commit, and checks it out if [checkout]. See there. */
	suspend fun create(
		name: String,
		startPoint: String? = null,
		checkout: Boolean = true,
		mode: CheckoutMode = CheckoutMode.SAFE,
		discard: Collection<String>? = null,
	): GitResult {
		if (checkout) {
			return checkout(mode, discard) { Target.NewBranch(name, startPoint) }
		}
		return io {
			createBranch(name, startPoint)
			GitResult.Done
		}
	}

	private fun createBranch(
		name: String,
		startPoint: String?,
	) {
		val command = git.branchCreate().setName(name)
		if (startPoint != null) {
			val remoteRef = remoteRefOf(startPoint)
			when {
				ObjectId.isId(startPoint) -> command.setStartPoint(RevWalk(repository).use { it.parseCommit(resolveCommit(startPoint)) })
				!isFullName(startPoint) && existsLocally(startPoint) -> command.setStartPoint(Constants.R_HEADS + startPoint)
				repository.exactRef(remoteRef) != null -> command.setStartPoint(remoteRef).setUpstreamMode(SetupUpstreamMode.TRACK)
				else -> command.setStartPoint(startPoint)
			}
		}
		repository.withConfigRestored { command.call() }
	}

	private fun remoteRefOf(name: String) = Constants.R_REMOTES + name.removePrefix(Constants.R_REMOTES)

	/**
	 * Discards the changes of [paths] and does [action]. If that fails, the files and the index are again what they
	 * were. What others staged meanwhile stays, except in [paths]. A file that was written meanwhile is left alone, and then the error tells where the discarded one is.
	 * Nothing is overwritten for it: what is in the way is first moved to the backup, and only then looked at.
	 */
	internal fun withoutChangesOf(
		paths: List<String>,
		action: () -> Unit,
	) {
		fun isThere(path: String) = Files.exists(fileAt(path).toPath(), LinkOption.NOFOLLOW_LINKS)

		// By content, as a file can be written twice within the precision of its time
		fun stateOf(file: File): ObjectId? =
			when {
				Files.isSymbolicLink(file.toPath()) -> {
					ObjectInserter.Formatter().idFor(Constants.OBJ_BLOB, Files.readSymbolicLink(file.toPath()).toString().toByteArray())
				}

				file.isFile -> {
					repository.newObjectInserter().use { inserter -> file.inputStream().use { inserter.idFor(Constants.OBJ_BLOB, file.length(), it) } }
				}

				else -> {
					null
				}
			}

		// The files have a directory of their own, as they can be called like anything
		val backup = Files.createTempDirectory(repository.directory.toPath(), "checkout-backup").toFile()
		val index = repository.indexFile.takeIf { it.isFile }?.readBytes()
		val (present, missing) = paths.partition(::isThere)
		val kept = present.filterNot { Files.isDirectory(fileAt(it).toPath(), LinkOption.NOFOLLOW_LINKS) }
		var discarded = emptyMap<String, ObjectId?>()
		var writtenMeanwhile = emptySet<String>()
		var isDiscarding = false
		try {
			kept.forEach { copy(fileAt(it), File(backup, "files/$it")) }
			if (index != null) File(backup, "index").writeBytes(index)
			isDiscarding = true
			restoreToHead(paths, deleteAdded = true)
			discarded = paths.associateWith { stateOf(fileAt(it)) }
			// Others can have written before that as well
			writtenMeanwhile = changedFromHead(paths)
			action()
		} catch (e: Throwable) {
			// The files are as they were, or as others wrote them meanwhile
			if (!isDiscarding) {
				deleteTree(backup)
				throw e
			}

			fun attempt(action: () -> Unit) = runCatching(action).onFailure(e::addSuppressed).isSuccess

			// Takes away what the discarding left there, and returns whether nothing is there then
			fun clear(path: String): Boolean {
				if (!isThere(path)) return true
				if (Files.isDirectory(fileAt(path).toPath(), LinkOption.NOFOLLOW_LINKS)) return false
				val current = File(backup, "replaced/$path")
				val isMoved =
					attempt {
						current.parentFile?.mkdirs()
						Files.move(fileAt(path).toPath(), current.toPath())
					}
				if (!isMoved) return false
				if (path !in writtenMeanwhile && (path !in discarded || stateOf(current) == discarded[path])) return true
				// It was written meanwhile. If it cannot go back it is still in the backup
				attempt { putNew(current, fileAt(path)) }
				return false
			}

			val isRestored =
				kept.map { path ->
					val copy = File(backup, "files/$path")
					!Files.exists(copy.toPath(), LinkOption.NOFOLLOW_LINKS) || (clear(path) && attempt { putNew(copy, fileAt(path)) })
				}
			val isDeleted = missing.map { path -> clear(path).also { if (it) deleteEmptyParents(fileAt(path)) } }
			val isIndexRestored = index == null || attempt { restoreInIndex(paths, DirCache.read(File(backup, "index"), repository.fs)) }
			if (false in isRestored || false in isDeleted || !isIndexRestored) throw GitException.NotRestored(backup, e)
			deleteTree(backup)
			throw e
		}
		deleteTree(backup)
	}

	/**
	 * The files that are in the way of a checkout. JGit only names the directory if a file comes in place of one. Then
	 * these are all in it that the last commit does not have like that, also ignored ones, as they would be lost.
	 */
	private fun filesOf(conflict: CheckoutConflictException): List<String> =
		conflict.conflictingPaths
			.orEmpty()
			.flatMap { path ->
				val isDirectory = Files.isDirectory(fileAt(path).toPath(), LinkOption.NOFOLLOW_LINKS)
				if (isDirectory) changedIn(path).ifEmpty { listOf(path) } else listOf(path)
			}.distinct()

	private fun changedIn(directory: String): List<String> =
		NameConflictTreeWalk(repository).use { walk ->
			val head = repository.resolve(Constants.HEAD)
			if (head == null) walk.addTree(EmptyTreeIterator()) else walk.addTree(RevWalk(repository).use { it.parseCommit(head).tree })
			walk.addTree(DirCacheIterator(repository.readDirCache()))
			walk.addTree(FileTreeIterator(repository))
			walk.isRecursive = true
			walk.filter = PathFilter.create(directory)
			buildList { while (walk.next()) if (!walk.idEqual(0, 1) || !walk.idEqual(0, 2)) add(walk.pathString) }
		}

	/** Those of [paths] that are not on the disk as the last commit has them. */
	private fun changedFromHead(paths: List<String>): Set<String> {
		val wanted = paths.toSet()
		return NameConflictTreeWalk(repository).use { walk ->
			val head = repository.resolve(Constants.HEAD)
			if (head == null) walk.addTree(EmptyTreeIterator()) else walk.addTree(RevWalk(repository).use { it.parseCommit(head).tree })
			// Its ids are those of what would be committed, after the conversion of line ends
			walk.addTree(FileTreeIterator(repository))
			walk.isRecursive = true
			walk.filter = PathFilterGroup.createFromStrings(paths)
			buildSet { while (walk.next()) if (walk.pathString in wanted && !walk.idEqual(0, 1)) add(walk.pathString) }
		}
	}

	/**
	 * Copies a file or a link to where nothing may be. The system looks for that and makes the file in one step, which
	 * moving a file does not promise. So if another one comes first this fails, and that one stays as it is.
	 */
	internal fun putNew(
		from: File,
		to: File,
	) {
		to.parentFile?.mkdirs()
		if (Files.isSymbolicLink(from.toPath())) {
			Files.createSymbolicLink(to.toPath(), Files.readSymbolicLink(from.toPath()))
			return
		}
		Files.newOutputStream(to.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { Files.copy(from.toPath(), it) }
		if (from.canExecute()) to.setExecutable(true)
	}

	/** Gives [paths], and what is in them, the entries that they have in [saved], and leaves all others alone. */
	private fun restoreInIndex(
		paths: List<String>,
		saved: DirCache,
	) {
		fun parentsOf(path: String) = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }

		fun entriesOf(index: DirCache) = (0 until index.entryCount).map(index::getEntry)
		val wanted = paths.toSet()
		val index = repository.lockDirCache()
		try {
			val restored = entriesOf(saved).filter { entry -> parentsOf(entry.pathString).any { it in wanted } }
			val restoredPaths = restored.mapTo(HashSet()) { it.pathString }
			val others = entriesOf(index).filterNot { it.pathString in wanted || it.pathString in restoredPaths }
			// An index with a file and a directory of the same name is broken
			val otherPaths = others.mapTo(HashSet()) { it.pathString }
			if (otherPaths.any { path -> parentsOf(path).any { it in restoredPaths } } || restoredPaths.any { path -> parentsOf(path).any { it in otherPaths } }) {
				throw IOException("Something else was staged in place of ${paths.joinToString()}")
			}
			val builder = index.builder()
			(others + restored).forEach(builder::add)
			if (!builder.commit()) throw IOException("The index could not be written")
		} finally {
			index.unlock()
		}
	}

	/** What to check out. JGit takes a short name for the tag if a tag and a branch have the same. */
	private sealed interface Target {
		class Existing(
			val fullName: String,
		) : Target

		class NewBranch(
			val name: String,
			val startPoint: String?,
		) : Target
	}

	private suspend fun checkout(
		mode: CheckoutMode,
		discard: Collection<String>?,
		select: () -> Target,
	): GitResult =
		io {
			val isForced = mode == CheckoutMode.FORCE && discard == null
			// The merge would go on in the other branch
			if (!isForced && operationState() in CARRIED_ALONG) throw GitException.OperationUnfinished()

			fun checkOut(fullName: String) {
				git
					.checkout()
					.setName(exact(fullName))
					.setForced(isForced)
					.call()
			}

			fun run() {
				when (val target = select()) {
					is Target.Existing -> {
						checkOut(target.fullName)
					}

					is Target.NewBranch -> {
						createBranch(target.name, target.startPoint)
						try {
							checkOut(Constants.R_HEADS + target.name)
						} catch (e: Throwable) {
							if (repository.branch != target.name) deleteBranch(target.name)
							throw e
						}
					}
				}
			}

			when (mode) {
				CheckoutMode.SAFE -> {
					stashes.alone {
						try {
							run()
							GitResult.Done
						} catch (e: CheckoutConflictException) {
							GitResult.LocalChanges(filesOf(e))
						}
					}
				}

				CheckoutMode.SMART -> {
					stashes.around {
						try {
							run()
							GitResult.Done
						} catch (e: CheckoutConflictException) {
							// Files that are not tracked are not stashed
							GitResult.LocalChanges(filesOf(e))
						}
					}
				}

				CheckoutMode.FORCE -> {
					stashes.alone {
						if (discard != null) {
							val inTheWay =
								try {
									run()
									return@alone GitResult.Done
								} catch (e: CheckoutConflictException) {
									filesOf(e)
								}
							if (!discard.containsAll(inTheWay)) return@alone GitResult.LocalChanges(inTheWay)
							return@alone try {
								withoutChangesOf(inTheWay, ::run)
								GitResult.Done
							} catch (e: CheckoutConflictException) {
								GitResult.LocalChanges(filesOf(e))
							}
						}
						run()
						// JGit leaves the files that it overwrote as conflicts in the index
						git.reset().setMode(ResetType.HARD).call()
						GitResult.Done
					}
				}
			}
		}

	private fun targetOf(name: String): Target {
		if (ObjectId.isId(name)) return Target.Existing(resolveCommit(name).name)
		if (isFullName(name) && branchRef(name) == null) return Target.Existing(resolveCommit(name).name)
		val localName = if (!isFullName(name) && existsLocally(name)) name else name.removePrefix(Constants.R_HEADS)
		val isRemote = isFullName(name) && name.startsWith(Constants.R_REMOTES)
		if (!isRemote && existsLocally(localName)) return Target.Existing(Constants.R_HEADS + localName)

		val remoteRef = remoteRefOf(name)
		// A tag or a commit
		if (repository.exactRef(remoteRef) == null) return Target.Existing(resolveCommit(name).name)

		fun tracks(branch: String) = BranchConfig(repository.config, branch).trackingBranch == remoteRef

		val remote = repository.getRemoteName(remoteRef) ?: remoteRef.removePrefix(Constants.R_REMOTES).substringBefore('/')
		val shortName = remoteRef.removePrefix("${Constants.R_REMOTES}$remote/")
		val locals = repository.refDatabase.getRefsByPrefix(Constants.R_HEADS).map { it.name.removePrefix(Constants.R_HEADS) }
		val tracking = if (shortName in locals && tracks(shortName)) shortName else locals.firstOrNull(::tracks)
		if (tracking != null) return Target.Existing(Constants.R_HEADS + tracking)

		val newNames =
			sequenceOf(shortName, "$remote-$shortName".replace('/', '-')) +
				generateSequence(1) { it + 1 }.map { "$remote-$shortName-$it".replace('/', '-') }
		return Target.NewBranch(newNames.first(::isFree), remoteRef)
	}

	/** Whether a branch can get this name. There cannot be both `feature` and `feature/sub`. */
	private fun isFree(name: String) = !existsLocally(name) && !repository.refDatabase.isNameConflicting(Constants.R_HEADS + name)

	private fun existsLocally(name: String) = repository.exactRef(Constants.R_HEADS + name) != null

	suspend fun rename(
		oldName: String,
		newName: String,
	) {
		io {
			repository.withConfigRestored {
				git
					.branchRename()
					.setOldName(Constants.R_HEADS + oldName)
					.setNewName(newName)
					.call()
			}
		}
	}

	/** Whether other branches, local or of remotes, have all the commits of [name]. */
	suspend fun isMerged(name: String): Boolean =
		io {
			RevWalk(repository).use { walk ->
				walk.markStart(walk.parseCommit(resolveCommit(Constants.R_HEADS + name)))
				val database = repository.refDatabase
				(database.getRefsByPrefix(Constants.R_HEADS) + database.getRefsByPrefix(Constants.R_REMOTES))
					.filter { it.name != Constants.R_HEADS + name }
					.mapNotNull { walk.parseIfPresent(it.objectId) }
					.forEach(walk::markUninteresting)
				walk.next() == null
			}
		}

	/** Deletes a local branch, also if its commits are nowhere else. */
	suspend fun delete(name: String) {
		io { deleteBranch(name) }
	}

	private fun deleteBranch(name: String) {
		repository.withConfigRestored {
			git
				.branchDelete()
				.setBranchNames(Constants.R_HEADS + name)
				.setForce(true)
				.call()
		}
	}

	/** Makes a local branch track [upstream], as `origin/main`, or nothing if it is null. */
	suspend fun setUpstream(
		name: String,
		upstream: String?,
	) {
		io {
			repository.changeConfig {
				if (upstream == null) {
					unset(ConfigConstants.CONFIG_BRANCH_SECTION, name, ConfigConstants.CONFIG_KEY_REMOTE)
					unset(ConfigConstants.CONFIG_BRANCH_SECTION, name, ConfigConstants.CONFIG_KEY_MERGE)
				} else {
					val fullName = Constants.R_REMOTES + upstream
					val remote = repository.getRemoteName(fullName) ?: upstream.substringBefore('/')
					track(name, remote, upstream.removePrefix("$remote/"))
				}
			}
		}
	}

	suspend fun tags(): List<GitTag> =
		io {
			RevWalk(repository).use { walk ->
				repository.refDatabase
					.getRefsByPrefix(Constants.R_TAGS)
					.map { ref ->
						val target = walk.parseAny(ref.objectId)
						GitTag(
							name = ref.name.removePrefix(Constants.R_TAGS),
							target = walk.peel(target).name,
							message = (target as? RevTag)?.fullMessage?.trim(),
						)
					}.reversed()
			}
		}

	/** Tags a commit. The tag has an author and a date only if there is a [message]. */
	suspend fun createTag(
		name: String,
		revision: String,
		message: String? = null,
		author: GitAuthor? = null,
		allowUnsigned: Boolean = false,
	) {
		io {
			val isAnnotated = !message.isNullOrBlank()
			if (isAnnotated && !allowUnsigned && GitSystemConfig.asksForSignedTags(repository)) throw GitException.SignatureWanted()
			val command = git.tag().setName(name)
			RevWalk(repository).use { command.setObjectId(it.parseCommit(resolveCommit(revision))) }
			command.setAnnotated(isAnnotated)
			if (isAnnotated) command.setMessage(message).setTagger(identityOf(author))
			command.call()
		}
	}

	suspend fun deleteTag(name: String) {
		io { git.tagDelete().setTags(name).call() }
	}
}

internal fun StoredConfig.track(
	branch: String,
	remote: String,
	remoteBranch: String,
) {
	setString(ConfigConstants.CONFIG_BRANCH_SECTION, branch, ConfigConstants.CONFIG_KEY_REMOTE, remote)
	setString(ConfigConstants.CONFIG_BRANCH_SECTION, branch, ConfigConstants.CONFIG_KEY_MERGE, Constants.R_HEADS + remoteBranch)
}
