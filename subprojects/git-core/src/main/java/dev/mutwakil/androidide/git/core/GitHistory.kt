package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.BlameLine
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.FileDiff
import dev.mutwakil.androidide.git.core.models.FileRevision
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitRef
import dev.mutwakil.androidide.git.core.models.GitRefKind
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.eclipse.jgit.diff.DiffConfig
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.errors.MissingObjectException
import org.eclipse.jgit.lib.Config
import org.eclipse.jgit.lib.ConfigConstants
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.patch.FileHeader
import org.eclipse.jgit.revwalk.FollowFilter
import org.eclipse.jgit.revwalk.RenameCallback
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevSort
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.AbstractTreeIterator
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.TreeWalk.OperationType
import org.eclipse.jgit.treewalk.WorkingTreeIterator
import org.eclipse.jgit.treewalk.filter.AndTreeFilter
import org.eclipse.jgit.treewalk.filter.NotIgnoredFilter
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.treewalk.filter.PathFilterGroup
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.util.io.BinaryHunkOutputStream
import org.eclipse.jgit.util.io.DisabledOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.zip.DeflaterOutputStream

/** Reads commits and compares versions. Changes nothing. */
class GitHistory internal constructor(
	repository: Repository,
) : GitComponent(repository) {
	companion object {
		internal const val MAX_FILE_SIZE = 4L * 1024 * 1024

		/** Commits past this many are taken for pushed. */
		private const val MAX_UNPUSHED = 2000
	}

	/** Changes when a branch, a tag, a stash or a remote does, or when something else is checked out. */
	suspend fun fingerprint(): String =
		io {
			val refs = repository.refDatabase.getRefsByPrefix(Constants.R_REFS).joinToString("\n") { "${it.name} ${it.objectId?.name}" }
			val head = repository.exactRef(Constants.HEAD)
			val config = File(repository.directory, Constants.CONFIG)
			// Only its reflog tells of the stashes before the last one
			val stashes = File(repository.directory, "${Constants.LOGS}/${Constants.R_STASH}")
			val stashesHash = if (stashes.exists()) stashes.readBytes().contentHashCode() else 0
			// The last branches are in it, also if another git went to one and back
			val log = File(repository.directory, "${Constants.LOGS}/${Constants.HEAD}")
			"$refs\n$stashesHash\n${log.lastModified()} ${log.length()}\n${head?.target?.name} ${head?.objectId?.name}\n${config.lastModified()} ${config.length()}"
		}

	/** Opens the log. The caller closes it. */
	suspend fun openLog(query: LogQuery): LogCursor {
		var opened: LogCursor? = null
		return try {
			io { open(query).also { opened = it } }
		} catch (e: CancellationException) {
			// The caller never gets it
			opened?.close()
			throw e
		}
	}

	private fun open(query: LogQuery): LogCursor {
		val walk = RevWalk(repository)
		return try {
			walk.sort(RevSort.TOPO)
			walk.sort(RevSort.COMMIT_TIME_DESC, true)
			if (query.path.isNotBlank()) {
				walk.treeFilter = AndTreeFilter.create(PathFilter.create(query.path.trim('/')), TreeFilter.ANY_DIFF)
			}
			val refs = refsByCommit(walk)
			val starts =
				if (query.refs.isEmpty()) {
					refs.keys
				} else {
					query.refs.map(::resolveCommit)
				}
			starts.forEach { walk.markStart(walk.parseCommit(it)) }
			LogCursor(walk, query, refs, unpushed())
		} catch (e: Throwable) {
			walk.close()
			throw e
		}
	}

	private fun refsByCommit(walk: RevWalk): Map<ObjectId, List<GitRef>> {
		val refs = LinkedHashMap<ObjectId, MutableList<GitRef>>()

		fun add(
			id: ObjectId?,
			ref: GitRef,
		) {
			val commit = walk.parseIfPresent(id)
			if (commit != null) refs.getOrPut(commit.id) { mutableListOf() } += ref
		}

		add(repository.resolve(Constants.HEAD), GitRef(Constants.HEAD, GitRefKind.HEAD))
		for ((prefix, kind) in listOf(
			Constants.R_HEADS to GitRefKind.LOCAL_BRANCH,
			Constants.R_REMOTES to GitRefKind.REMOTE_BRANCH,
			Constants.R_TAGS to GitRefKind.TAG,
		)) {
			repository.refDatabase
				.getRefsByPrefix(prefix)
				.filterNot { it.isSymbolic }
				.forEach { add(it.objectId, GitRef(it.name.removePrefix(prefix), kind)) }
		}
		return refs
	}

	/** The commits of local branches that no remote branch has, or none if there is no remote branch. */
	private fun unpushed(): Set<ObjectId> {
		val database = repository.refDatabase
		val remote = database.getRefsByPrefix(Constants.R_REMOTES).mapNotNull { it.objectId }
		if (remote.isEmpty()) return emptySet()
		return RevWalk(repository).use { walk ->
			walk.isRetainBody = false
			val heads = database.getRefsByPrefix(Constants.R_HEADS).mapNotNull { it.objectId } + listOfNotNull(repository.resolve(Constants.HEAD))
			heads.mapNotNull(walk::parseIfPresent).forEach(walk::markStart)
			remote.mapNotNull(walk::parseIfPresent).forEach(walk::markUninteresting)
			walk.asSequence().take(MAX_UNPUSHED).mapTo(HashSet()) { it.id.copy() }
		}
	}

	/** The commits that [to] has and [from] does not, the newest first, without the first [skip] of them. */
	suspend fun commitsBetween(
		from: String?,
		to: String,
		limit: Int = 200,
		skip: Int = 0,
	): List<GitCommit> =
		io {
			RevWalk(repository).use { walk ->
				walk.sort(RevSort.TOPO)
				walk.markStart(walk.parseCommit(resolveCommit(to)))
				if (from != null) walk.markUninteresting(walk.parseCommit(resolveCommit(from)))
				walk.asSequence().drop(skip).take(limit).map { it.toGitCommit(false) }.toList()
			}
		}

	/** How many commits [to] has and [from] does not. */
	suspend fun countBetween(
		from: String?,
		to: String,
	): Int =
		io {
			RevWalk(repository).use { walk ->
				walk.markStart(walk.parseCommit(resolveCommit(to)))
				if (from != null) walk.markUninteresting(walk.parseCommit(resolveCommit(from)))
				walk.count { true.also { ensureActive() } }
			}
		}

	suspend fun commit(revision: String): GitCommit =
		io {
			RevWalk(repository).use { it.parseCommit(resolveCommit(revision)).toGitCommit(false) }
		}

	/** The messages of the last commits, for the user to use again. */
	suspend fun recentMessages(limit: Int = 20): List<String> =
		io {
			val head = repository.resolve(Constants.HEAD) ?: return@io emptyList()
			RevWalk(repository).use { walk ->
				walk.markStart(walk.parseCommit(head))
				walk.asSequence().map { it.fullMessage.trim() }.filter { it.isNotEmpty() }.distinct().take(limit).toList()
			}
		}

	/** The names of who wrote the last commits. */
	suspend fun authors(limit: Int = 1000): List<String> =
		io {
			val head = repository.resolve(Constants.HEAD) ?: return@io emptyList()
			RevWalk(repository).use { walk ->
				walk.markStart(walk.parseCommit(head))
				walk.asSequence().take(limit).map { it.authorIdent.name }.distinct().sortedBy { it.lowercase() }.toList()
			}
		}

	/** The version before the commit [hash], which is that of its first parent. */
	suspend fun parentOf(hash: String): GitVersion =
		io {
			RevWalk(repository).use { walk ->
				val commit = walk.parseCommit(resolveCommit(hash))
				if (commit.parentCount == 0) GitVersion.Empty else GitVersion.Commit(commit.getParent(0).name)
			}
		}

	/** The files that differ between two versions. */
	suspend fun changes(
		from: GitVersion,
		to: GitVersion,
	): List<FileChange> =
		io {
			formatter(DisabledOutputStream.INSTANCE).use { formatter ->
				formatter.pathFilter = filterFor(to, emptyList())
				formatter.scan(treeOf(from), treeOf(to)).map { entry ->
					ensureActive()
					entry.toFileChange()
				}
			}
		}

	/** Compares a file in two versions. [oldPath] is its path in [from], if that is another one. */
	suspend fun diff(
		path: String,
		from: GitVersion,
		to: GitVersion,
		oldPath: String = path,
		context: Int = 3,
		ignoreWhitespace: Boolean = false,
	): FileDiff =
		io {
			val old = read(from, oldPath) ?: ByteArray(0)
			val new = read(to, path) ?: ByteArray(0)
			ensureActive()
			DiffBuilder.build(old, new, context, ignoreWhitespace)
		}

	/** The text of a file in a version, or null if it is not there. */
	suspend fun content(
		path: String,
		version: GitVersion,
	): ByteArray? = io { read(version, path) }

	/**
	 * The changes between two versions as a patch that `git apply` takes. These are bytes, as every file in it
	 * keeps its own encoding.
	 */
	suspend fun patch(
		from: GitVersion,
		to: GitVersion,
		paths: Collection<String> = emptyList(),
	): ByteArray =
		io {
			val out = ByteArrayOutputStream()
			formatter(out).use { formatter ->
				// JGit leaves the content out of a renamed file that is not text, and git cannot apply that
				formatter.isDetectRenames = false
				formatter.setBinaryFileThreshold(MAX_FILE_SIZE.toInt())
				// Git applies a binary patch only with the full names of its objects
				formatter.setAbbreviationLength(Constants.OBJECT_ID_STRING_LENGTH)
				formatter.pathFilter = filterFor(to, paths)
				for (entry in formatter.scan(treeOf(from), treeOf(to))) {
					ensureActive()
					val header = formatter.toFileHeader(entry)
					if (header.patchType == FileHeader.PatchType.UNIFIED) {
						formatter.format(entry)
						formatter.flush()
					} else {
						out.writeBinary(
							header,
							old = if (entry.changeType == DiffEntry.ChangeType.ADD) null else read(from, entry.oldPath),
							new = if (entry.changeType == DiffEntry.ChangeType.DELETE) null else read(to, entry.newPath),
						)
					}
				}
			}
			out.toByteArray()
		}

	/** Writes both contents, the new one first, as git does. JGit only writes that they differ. */
	private fun OutputStream.writeBinary(
		header: FileHeader,
		old: ByteArray?,
		new: ByteArray?,
	) {
		val text = String(header.buffer, header.startOffset, header.endOffset - header.startOffset, Charsets.ISO_8859_1)
		write(text.substringBefore("\n--- ").trimEnd('\n').toByteArray(Charsets.ISO_8859_1))
		write("\nGIT binary patch\n".toByteArray())
		for (content in listOf(new ?: ByteArray(0), old ?: ByteArray(0))) {
			write("literal ${content.size}\n".toByteArray())
			val packed = ByteArrayOutputStream()
			DeflaterOutputStream(packed).use { it.write(content) }
			BinaryHunkOutputStream(this).apply {
				write(packed.toByteArray())
				flush()
			}
			write("\n".toByteArray())
		}
	}

	/** The commits that changed a file, the newest first, also under the names that it had before. */
	suspend fun fileHistory(
		path: String,
		limit: Int = 300,
	): List<FileRevision> =
		io {
			val head = repository.resolve(Constants.HEAD) ?: return@io emptyList()
			val names = mutableListOf(path)
			val oldNames = HashMap<ObjectId, String>()
			val filter = FollowFilter.create(path, repository.config.get(DiffConfig.KEY))
			filter.renameCallback =
				object : RenameCallback() {
					override fun renamed(entry: DiffEntry) = Unit

					override fun renamed(
						entry: DiffEntry,
						commit: RevCommit,
					) {
						names += entry.oldPath
						oldNames[commit.id.copy()] = entry.oldPath
					}
				}
			RevWalk(repository).use { walk ->
				walk.treeFilter = filter
				walk.markStart(walk.parseCommit(head))
				val revisions = mutableListOf<FileRevision>()
				var name = path
				while (revisions.size < limit) {
					ensureActive()
					val commit = walk.next() ?: break
					// A commit of another line, from before the renaming, can still have it under one of the other names
					val found = (listOf(name) + names).firstOrNull { TreeWalk.forPath(repository, it, commit.tree)?.use { true } == true }
					revisions += FileRevision(commit.toGitCommit(false), found ?: name)
					oldNames[commit.id]?.let { name = it }
				}
				revisions
			}
		}

	/** Who changed each line of the file on disk last, and when. */
	suspend fun blame(path: String): List<BlameLine> =
		io {
			val result = git.blame().setFilePath(path).setFollowFileRenames(true).call() ?: return@io emptyList()
			result.computeAll()
			val contents = result.resultContents
			(0 until contents.size()).map { line ->
				val commit = result.getSourceCommit(line)
				val author = result.getSourceAuthor(line)
				BlameLine(
					number = line + 1,
					text = contents.getString(line),
					hash = commit?.name,
					author = author?.name.orEmpty(),
					timestamp = author?.`when`?.time ?: 0,
					summary = commit?.shortMessage.orEmpty(),
				)
			}
		}

	private fun formatter(out: OutputStream) =
		DiffFormatter(out).apply {
			setRepository(repository)
			isDetectRenames = true
		}

	/** Leaves out what git ignores, as the build directories, if [to] is the files on disk. */
	private fun filterFor(
		to: GitVersion,
		paths: Collection<String>,
	): TreeFilter {
		val inPaths = if (paths.isEmpty()) TreeFilter.ALL else PathFilterGroup.createFromStrings(paths)
		return if (to == GitVersion.WorkTree) AndTreeFilter.create(NotIgnoredFilter(1), inPaths) else inPaths
	}

	private fun treeOf(version: GitVersion): AbstractTreeIterator =
		when (version) {
			GitVersion.Empty -> {
				EmptyTreeIterator()
			}

			GitVersion.WorkTree -> {
				WorkTreeIterator()
			}

			is GitVersion.Commit -> {
				treeOf(resolveCommit(version.hash))
			}

			is GitVersion.Stash -> {
				val commit = resolveCommit(version.hash)
				untrackedOf(version)?.let { treeOfBoth(commit, it) } ?: treeOf(commit)
			}
		}

	/** The files of two commits that have none in common. */
	private fun treeOfBoth(
		first: ObjectId,
		second: ObjectId,
	): AbstractTreeIterator =
		RevWalk(repository).use { walk ->
			val files = DirCache.newInCore()
			files.builder().apply {
				for (commit in listOf(first, second)) {
					addTree(ByteArray(0), DirCacheEntry.STAGE_0, walk.objectReader, walk.parseCommit(commit).tree)
				}
				finish()
			}
			DirCacheIterator(files)
		}

	private fun treeOf(commit: ObjectId): AbstractTreeIterator =
		repository.newObjectReader().use { reader ->
			RevWalk(reader).use { walk -> CanonicalTreeParser(null, reader, walk.parseCommit(commit).tree) }
		}

	/** The commit with the files of a stash that were not tracked, or null if it has none. */
	private fun untrackedOf(stash: GitVersion.Stash): ObjectId? =
		RevWalk(repository).use { walk ->
			val commit = walk.parseCommit(resolveCommit(stash.hash))
			if (commit.parentCount > 2) commit.getParent(2).id else null
		}

	/**
	 * The files on disk as git would commit them. JGit takes them for changed if git only converts their line
	 * ends, and ignores a file that matches a pattern even if it is tracked.
	 */
	private inner class WorkTreeIterator : FileTreeIterator {
		private val index: DirCache

		/** A file staged after this can have been changed again within the time that its file system tells apart. */
		private val certainUntil: Instant
		private val converted: ConvertedFiles
		private val modes: ConfiguredModes
		private var convertedPath: String? = null
		private var convertedId = ByteArray(0)

		constructor() : super(this@GitHistory.repository) {
			certainUntil = Instant.ofEpochMilli(this@GitHistory.repository.indexFile.lastModified()).minusSeconds(2)
			index = this@GitHistory.repository.readDirCache()
			converted = ConvertedFiles(index)
			modes = ConfiguredModes(this@GitHistory.repository.config)
			useConfiguredMode()
		}

		private constructor(parent: WorkTreeIterator, directory: File) : super(parent, directory, parent.fs) {
			index = parent.index
			converted = parent.converted
			certainUntil = parent.certainUntil
			modes = parent.modes
			useConfiguredMode()
		}

		override fun next(delta: Int) {
			super.next(delta)
			useConfiguredMode()
		}

		override fun back(delta: Int) {
			super.back(delta)
			useConfiguredMode()
		}

		override fun reset() {
			super.reset()
			useConfiguredMode()
		}

		/** What is only different on this file system is no change. */
		private fun useConfiguredMode() {
			if (!eof()) mode = modes.of(FileMode.fromBits(mode)) { index.getEntry(entryPathString)?.fileMode }.bits
		}

		override fun enterSubtree(): AbstractTreeIterator = WorkTreeIterator(this, entryFile)

		override fun isEntryIgnored(): Boolean {
			if (!super.isEntryIgnored()) return false
			val path = entryPathString
			return index.getEntry(path) == null && index.getEntriesWithin(path).isEmpty()
		}

		private val isFile: Boolean
			get() = entryFileMode.objectType == Constants.OBJ_BLOB

		override fun idBuffer(): ByteArray {
			if (!isFile) return super.idBuffer()
			val path = entryPathString
			if (path != convertedPath) {
				convertedId = ByteArray(Constants.OBJECT_ID_LENGTH).also { idOf(path).copyRawTo(it, 0) }
				convertedPath = path
			}
			return convertedId
		}

		override fun idOffset(): Int = if (isFile) 0 else super.idOffset()

		private fun idOf(path: String): ObjectId {
			val known = index.getEntry(path)
			if (known != null && known.stage == DirCacheEntry.STAGE_0 &&
				compareMetadata(known) == MetadataDiff.EQUAL &&
				known.lastModifiedInstant.isBefore(certainUntil)
			) {
				return known.objectId
			}
			return converted.open(path) { file ->
				file.openEntryStream().use { ObjectInserter.Formatter().idFor(Constants.OBJ_BLOB, file.entryContentLength, it) }
			} ?: ObjectId.zeroId()
		}

		// Larger ones are not compared by their lines
		private val isConverted: Boolean
			get() = isFile && entryLength <= MAX_FILE_SIZE

		override fun getEntryContentLength(): Long =
			(if (isConverted) converted.open(entryPathString) { it.entryContentLength } else null) ?: super.getEntryContentLength()

		override fun openEntryStream(): InputStream =
			(if (isConverted) converted.open(entryPathString) { file -> file.openEntryStream().use { it.readBytes() } } else null)
				?.inputStream()
				?: super.openEntryStream()
	}

	/** Which modes of files the config lets git trust, as a file system can be without them. */
	private class ConfiguredModes(
		config: Config,
	) {
		private val hasExecutables = config.getBoolean(ConfigConstants.CONFIG_CORE_SECTION, ConfigConstants.CONFIG_KEY_FILEMODE, true)
		private val hasLinks = config.getBoolean(ConfigConstants.CONFIG_CORE_SECTION, ConfigConstants.CONFIG_KEY_SYMLINKS, true)

		/** The mode that git takes for a file that is [onDisk], where [inIndex] is null for one that is not tracked. */
		fun of(
			onDisk: FileMode,
			inIndex: () -> FileMode?,
		): FileMode {
			val isFile = onDisk == FileMode.REGULAR_FILE || onDisk == FileMode.EXECUTABLE_FILE
			if (!isFile || (hasExecutables && hasLinks)) return onDisk
			val known = inIndex()
			return when {
				!hasLinks && known == FileMode.SYMLINK -> known
				hasExecutables -> onDisk
				known == FileMode.EXECUTABLE_FILE -> known
				else -> FileMode.REGULAR_FILE
			}
		}
	}

	/** The files on disk as git would commit them: with their line ends, and with the targets of symbolic links. */
	private inner class ConvertedFiles(
		private val index: DirCache,
	) {
		// Listed once, however many files are opened
		private val files = FileTreeIterator(repository)

		/** Returns null if there is no such file. */
		fun <T> open(
			path: String,
			use: (WorkingTreeIterator) -> T,
		): T? =
			TreeWalk(repository).use { walk ->
				walk.setOperationType(OperationType.CHECKIN_OP)
				walk.isRecursive = true
				files.reset()
				walk.addTree(files)
				walk.addTree(DirCacheIterator(index))
				// Only with the index does it look at the attributes of the file
				files.setDirCacheIterator(walk, 1)
				walk.filter = PathFilterGroup.createFromStrings(path)
				if (!walk.next() || walk.pathString != path) return null
				walk.getTree(0, WorkingTreeIterator::class.java)?.let(use)
			}
	}

	private fun read(
		version: GitVersion,
		path: String,
	): ByteArray? =
		when (version) {
			GitVersion.Empty -> {
				null
			}

			GitVersion.WorkTree -> {
				ConvertedFiles(repository.readDirCache()).open(path) { file ->
					if (file.entryFileMode == FileMode.GITLINK) {
						subproject(file.entryObjectId)
					} else {
						if (file.entryLength > MAX_FILE_SIZE) throw GitException.FileTooLarge(path)
						file.openEntryStream().use { it.readBytes() }
					}
				}
			}

			is GitVersion.Commit -> {
				read(resolveCommit(version.hash), path)
			}

			is GitVersion.Stash -> {
				read(resolveCommit(version.hash), path) ?: untrackedOf(version)?.let { read(it, path) }
			}
		}

	private fun read(
		commit: ObjectId,
		path: String,
	): ByteArray? =
		RevWalk(repository).use { walk ->
			TreeWalk.forPath(repository, path, walk.parseCommit(commit).tree)?.use { tree ->
				if (tree.getFileMode(0) == FileMode.GITLINK) return subproject(tree.getObjectId(0))
				val loader = walk.objectReader.open(tree.getObjectId(0))
				if (loader.size > MAX_FILE_SIZE) throw GitException.FileTooLarge(path)
				loader.bytes
			}
		}

	/** What git shows for a submodule, whose commits are not in this repository. */
	private fun subproject(commit: ObjectId) = "Subproject commit ${commit.name}\n".toByteArray()

	private fun DiffEntry.toFileChange(): FileChange =
		when (changeType) {
			DiffEntry.ChangeType.ADD, null -> FileChange(newPath, ChangeType.ADDED)
			DiffEntry.ChangeType.COPY -> FileChange(newPath, ChangeType.ADDED)
			DiffEntry.ChangeType.MODIFY -> FileChange(newPath, ChangeType.MODIFIED)
			DiffEntry.ChangeType.DELETE -> FileChange(oldPath, ChangeType.DELETED)
			DiffEntry.ChangeType.RENAME -> FileChange(newPath, ChangeType.RENAMED, oldPath)
		}
}

/** The commit that [id] leads to, or null if it is none or was not fetched, as in a shallow clone. */
internal fun RevWalk.parseIfPresent(id: ObjectId?): RevCommit? =
	try {
		id?.let { peel(parseAny(it)) as? RevCommit }
	} catch (_: MissingObjectException) {
		null
	}

internal fun RevCommit.toGitCommit(hasBeenPushed: Boolean): GitCommit {
	val author = authorIdent
	return GitCommit(
		hash = name,
		shortHash = name.take(8),
		authorName = author.name,
		authorEmail = author.emailAddress,
		message = fullMessage.trim(),
		timestamp = author.`when`.time,
		parentHashes = parents.map { it.name },
		hasBeenPushed = hasBeenPushed,
	)
}
