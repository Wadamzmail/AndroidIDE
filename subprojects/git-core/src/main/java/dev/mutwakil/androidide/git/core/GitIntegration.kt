package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitHead
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.MergeOptions.FastForward
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.RebaseStep
import dev.mutwakil.androidide.git.core.models.ResetMode
import org.eclipse.jgit.api.CherryPickResult
import org.eclipse.jgit.api.MergeCommand.FastForwardMode
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.api.MergeResult.MergeStatus
import org.eclipse.jgit.api.RebaseCommand
import org.eclipse.jgit.api.RebaseCommand.InteractiveHandler
import org.eclipse.jgit.api.RebaseResult
import org.eclipse.jgit.api.errors.CheckoutConflictException
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheCheckout
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.events.RefsChangedEvent
import org.eclipse.jgit.internal.storage.file.LockFile
import org.eclipse.jgit.internal.storage.file.RefDirectory
import org.eclipse.jgit.internal.storage.file.ReflogWriter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.RebaseTodoLine
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.merge.ThreeWayMerger
import org.eclipse.jgit.revwalk.RevSort
import org.eclipse.jgit.revwalk.RevTree
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.treewalk.AbstractTreeIterator
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.util.Base64
import java.io.File
import java.io.IOException

/** Operations that combine commits, move branches and rewrite the history. */
class GitIntegration internal constructor(
	repository: Repository,
	private val stashes: GitStashes,
) : GitComponent(repository) {

	/** Lets operations make commits without a signature even if the git config asks for one. */
	@Volatile
	var allowUnsigned = false

	/** To be called before anything of a new operation is done. */
	internal fun checkCanBegin() {
		if (operationState() != GitOperationState.NONE) throw GitException.OperationUnfinished()
		checkSignature()
	}

	private fun checkSignature() {
		if (!allowUnsigned && GitSystemConfig.asksForSignature(repository)) throw GitException.SignatureWanted()
	}

	suspend fun merge(
		revision: String,
		options: MergeOptions = MergeOptions(),
	): GitResult =
		io {
			stashes.alone {
				checkCanBegin()
				val ref = branchRef(revision) ?: repository.findRef(revision)
				val command =
					git
						.merge()
						.setSquash(options.squash)
						.setCommit(options.commit)
						.setFastForward(
							when (options.fastForward) {
								FastForward.ALLOWED -> FastForwardMode.FF
								FastForward.ONLY -> FastForwardMode.FF_ONLY
								FastForward.NEVER -> FastForwardMode.NO_FF
							},
						)
				if (ref != null) command.include(ref) else command.include(resolveCommit(revision))
				if (!options.message.isNullOrBlank()) command.setMessage(options.message)
				val merged = if (options.squash) resolveCommit(revision) else null
				try {
					squashing.during(merged) { resultOf(command.call()) }
				} catch (e: CheckoutConflictException) {
					GitResult.LocalChanges(e.conflictingPaths.orEmpty())
				}
			}
		}

	internal fun resultOf(result: MergeResult): GitResult =
		when (result.mergeStatus) {
			MergeStatus.ALREADY_UP_TO_DATE -> {
				GitResult.UpToDate
			}

			MergeStatus.CONFLICTING -> {
				stoppedWithConflicts()
			}

			MergeStatus.CHECKOUT_CONFLICT -> {
				GitResult.LocalChanges(result.checkoutConflicts.orEmpty())
			}

			MergeStatus.FAILED -> {
				GitResult.LocalChanges(
					result.failingPaths
						.orEmpty()
						.keys
						.toList(),
				)
			}

			MergeStatus.ABORTED, MergeStatus.NOT_SUPPORTED, null -> {
				GitResult.Failed(result.mergeStatus?.toString().orEmpty())
			}

			else -> {
				GitResult.Done
			}
		}

	private fun stoppedWithConflicts(): GitResult.Conflicts {
		restoreBinaryConflicts()
		return GitResult.Conflicts(conflictingPaths())
	}

	/** Puts the commits of the current branch on top of [upstream]. Local changes are stashed meanwhile. */
	suspend fun rebase(upstream: String): GitResult =
		io {
			checkCanBegin()
			val target = resolveCommit(upstream)
			stashes.around {
				resultOf(
					git
						.rebase()
						.setUpstream(target)
						.setUpstreamName(upstream)
						.call(),
				)
			}
		}

	internal fun resultOf(result: RebaseResult): GitResult =
		when (result.status) {
			RebaseResult.Status.UP_TO_DATE -> {
				GitResult.UpToDate
			}

			RebaseResult.Status.STOPPED -> {
				stoppedWithConflicts()
			}

			// The commit to rebase on could not be checked out
			RebaseResult.Status.CONFLICTS -> {
				GitResult.LocalChanges(result.conflicts.orEmpty())
			}

			RebaseResult.Status.EDIT -> {
				GitResult.StoppedForEdit
			}

			RebaseResult.Status.UNCOMMITTED_CHANGES -> {
				GitResult.LocalChanges(result.uncommittedChanges.orEmpty())
			}

			RebaseResult.Status.FAILED -> {
				GitResult.LocalChanges(
					result.failingPaths
						.orEmpty()
						.keys
						.toList(),
				)
			}

			RebaseResult.Status.NOTHING_TO_COMMIT -> {
				GitResult.Conflicts(emptyList())
			}

			RebaseResult.Status.STASH_APPLY_CONFLICTS -> {
				GitResult.StashNotRestored(hash = "", message = "autostash", outcome = GitResult.Done)
			}

			else -> {
				GitResult.Done
			}
		}

	/** What a rebase would change: the full name of the current branch, or the last commit if there is none. */
	suspend fun target(): String = io { repository.fullBranch }

	/** The commits from [hash] to the last one as steps of an interactive rebase, the oldest first. */
	suspend fun rebaseSteps(hash: String): List<RebaseStep> =
		io {
			commitsSinceParentOf(hash).map { RebaseStep(it) }
		}

	private fun commitsSinceParentOf(hash: String): List<GitCommit> =
		RevWalk(repository).use { walk ->
			val first = walk.parseCommit(resolveCommit(hash))
			val head = walk.parseCommit(resolveCommit(Constants.HEAD))
			if (first.parentCount != 1 || !walk.isMergedInto(first, head)) throw GitException.CannotEditHistory(first.name)
			walk.reset()
			walk.sort(RevSort.TOPO)
			walk.sort(RevSort.REVERSE, true)
			walk.markStart(head)
			walk.markUninteresting(walk.parseCommit(first.getParent(0)))
			walk.map { commit ->
				if (commit.parentCount != 1) throw GitException.CannotEditHistory(commit.name)
				commit.toGitCommit(false)
			}
		}

	/**
	 * Rewrites the commits of [steps], in their order. They must be all the commits from one of them to the
	 * last one of the current branch, as [rebaseSteps] gives them. If [target] is given, it is refused if that is
	 * not what would be changed, as another branch can have the same commits.
	 */
	suspend fun rebaseInteractively(
		steps: List<RebaseStep>,
		target: String? = null,
	): GitResult =
		io {
			fun checkTarget() {
				if (target != null && target != repository.fullBranch) throw GitException.HistoryMoved()
			}
			require(steps.isNotEmpty())
			checkCanBegin()
			checkTarget()
			val oldest = oldestOf(steps)
			val hashes = steps.mapTo(HashSet()) { it.commit.hash }
			val commits = commitsSinceParentOf(oldest.hash)
			if (commits.mapTo(HashSet()) { it.hash } != hashes) throw GitException.HistoryMoved()
			val base = resolveCommit(oldest.parentHashes.single())
			require(steps.firstOrNull { it.action != RebaseAction.DROP }?.action !in SQUASHING) { "The first commit has none before it to go into" }
			val kept = withoutEmptyPicks(steps.filter { it.action != RebaseAction.DROP }, base)
			if (kept.isEmpty()) {
				return@io stashes.around {
					checkTarget()
					dropAll(ObjectId.fromString(commits.last().hash), base)
				}
			}

			val handler = StepsHandler(kept, hashes)
			val result =
				stashes.around {
					checkTarget()
					resultOf(
						git
							.rebase()
							.setUpstream(base)
							.runInteractively(handler)
							.call(),
					)
				}
			if (handler.hasMoved) throw GitException.HistoryMoved()
			result
		}

	/** Moves the branch from [tip] to [base], with the files. */
	private fun dropAll(
		tip: ObjectId,
		base: ObjectId,
	): GitResult {
		// First, as nothing may change if it is locked
		val index = repository.lockDirCache()
		try {
			val (from, to) = RevWalk(repository).use { walk -> walk.parseCommit(tip).tree to walk.parseCommit(base).tree }
			val branch = repository.fullBranch?.takeIf { it.startsWith(Constants.R_HEADS) } ?: Constants.HEAD
			moveHead(tip, base, branch = branch)
			val checkout = DirCacheCheckout(repository, from, index, to)
			checkout.setFailOnConflict(true)
			val isWhole =
				try {
					checkout.checkout()
				} catch (_: org.eclipse.jgit.errors.CheckoutConflictException) {
					// Files that are not tracked are in the way. Nothing was changed yet
					moveBack(branch, base, tip)
					return GitResult.LocalChanges(checkout.conflicts)
				} catch (e: Throwable) {
					runCatching { moveBack(branch, base, tip) }.onFailure(e::addSuppressed)
					throw e
				}
			if (!isWhole) {
				val left = checkout.toBeDeleted.filter { fileAt(it).exists() }
				if (left.isNotEmpty()) throw IOException("These files could not be deleted: ${left.joinToString()}")
			}
			return GitResult.Done
		} finally {
			index.unlock()
		}
	}

	/** Moves [branch], which must be checked out, or HEAD if none is. It had no commits if [from] is null. */
	private fun moveHead(
		from: ObjectId?,
		to: ObjectId,
		operation: String = "rebase",
		branch: String,
	) {
		val message = "$operation: moving to ${to.name}"
		if (branch == Constants.HEAD && from != null) {
			if (!moveDetachedHead(from, to, message)) throw GitException.HeadChanged()
			return
		}
		val update = repository.updateRef(Constants.HEAD)
		// The update is for what HEAD points to now, also if that changes before it is made
		if (update.ref.leaf.name != branch) throw GitException.HeadChanged()
		move(update, from, to, message)
	}

	/** Moves [branch] from [from] to where it was, also if something else was checked out after it was moved. */
	private fun moveBack(
		branch: String,
		from: ObjectId,
		to: ObjectId,
	) {
		val message = "moving back to ${to.name}"
		if (branch == Constants.HEAD) {
			// No branch was moved, so there is nothing to move back if another thing is checked out now
			moveDetachedHead(from, to, message)
			return
		}
		val ofHead = repository.updateRef(Constants.HEAD)
		// So that the log of HEAD tells of it too if the branch is checked out
		move(if (ofHead.ref.leaf.name == branch) ofHead else repository.updateRef(branch), from, to, message)
	}

	private fun move(
		update: RefUpdate,
		from: ObjectId?,
		to: ObjectId,
		message: String,
	) {
		update.setNewObjectId(to)
		update.setExpectedOldObjectId(from ?: ObjectId.zeroId())
		update.setRefLogMessage(message, false)
		checkMoved(repository, update, update.forceUpdate(), from)
	}

	/**
	 * Moves HEAD if it is at the commit [from] without a branch, and returns whether it was. JGit looks whether there
	 * is a branch before it locks HEAD, and would replace one that is checked out in between.
	 */
	private fun moveDetachedHead(
		from: ObjectId,
		to: ObjectId,
		message: String,
	): Boolean {
		val file = File(repository.directory, Constants.HEAD)
		val lock = LockFile(file)
		if (!lock.lock()) throw GitException.Locked(File(file.path + Constants.LOCK_SUFFIX), IOException("HEAD is locked"))
		try {
			if (file.readText().trim() != from.name) return false
			lock.write("${to.name}\n".toByteArray())
			// First, as JGit does it. If it cannot be written, HEAD stays where it is
			(repository.refDatabase as? RefDirectory)?.let { refs ->
				ReflogWriter(refs).log(Constants.HEAD, from, to, PersonIdent(repository), message)
			}
			if (!lock.commit()) throw IOException("HEAD could not be written")
		} finally {
			lock.unlock()
		}
		repository.fireEvent(RefsChangedEvent())
		return true
	}

	/** The first of the commits, before they were put in another order. */
	private fun oldestOf(steps: List<RebaseStep>): GitCommit {
		val hashes = steps.mapTo(HashSet()) { it.commit.hash }
		return steps.map { it.commit }.single { it.parentHashes.singleOrNull() !in hashes }
	}

	/**
	 * Leaves out the steps that would change nothing, because the changes of the commit are there already. JGit
	 * makes no commit for them, and would squash or reword the commit before instead.
	 */
	private fun withoutEmptyPicks(
		steps: List<RebaseStep>,
		base: ObjectId,
	): List<RebaseStep> =
		RevWalk(repository).use { walk ->
			val result = mutableListOf<RebaseStep>()
			var tree: ObjectId? = walk.parseCommit(base).tree
			var head: ObjectId? = base
			// Whether the commit that the next squashed ones go into was left out
			var needsFirst = false
			for (step in steps) {
				val commit = walk.parseCommit(ObjectId.fromString(step.commit.hash))
				val parent = walk.parseCommit(commit.getParent(0))
				val isUnchanged = head == parent.id
				val before = tree
				// Null after a conflict, as nobody knows how it will be resolved
				tree = if (isUnchanged) commit.tree else before?.let { mergeTrees(it, commit.tree, parent.tree) }
				val isEmpty = !isUnchanged && before != null && tree == before
				val isSquashed = step.action in SQUASHING
				head = if (isUnchanged && step.action == RebaseAction.PICK) commit.id else null

				when {
					!isEmpty && isSquashed && needsFirst -> {
						result += step.copy(action = if (step.message == null) RebaseAction.PICK else RebaseAction.REWORD)
						needsFirst = false
					}

					!isEmpty -> {
						result += step
						needsFirst = false
					}

					!isSquashed -> {
						needsFirst = true
					}

					// Its message is that of the whole group
					!needsFirst && step.message != null -> {
						val first = result.indexOfLast { it.action !in SQUASHING }
						if (first < result.lastIndex) {
							result += result.removeAt(result.lastIndex).copy(action = RebaseAction.SQUASH, message = step.message)
						} else if (result[first].action != RebaseAction.EDIT) {
							result[first] = result[first].copy(action = RebaseAction.REWORD, message = step.message)
						}
					}
				}
			}
			result
		}

	/** The tree of [ours] with the changes from [base] to [theirs], or null if they conflict. */
	private fun mergeTrees(
		ours: ObjectId,
		theirs: ObjectId,
		base: ObjectId,
	): ObjectId? {
		val merger = MergeStrategy.RECURSIVE.newMerger(repository, true) as ThreeWayMerger
		merger.setBase(base)
		return if (merger.merge(ours, theirs)) merger.resultTreeId else null
	}

	/**
	 * The new messages by the commit of the step at which JGit asks for them: that of a reworded commit, and the
	 * last of a group with a squashed one.
	 */
	private fun messagesOf(steps: List<RebaseStep>): Map<String, String> {
		val messages = LinkedHashMap<String, String>()
		var hasSquashed = false
		var message: String? = null
		for ((i, step) in steps.withIndex()) {
			if (step.action == RebaseAction.REWORD) step.message?.let { messages[step.commit.hash] = it }
			if (step.action !in SQUASHING) continue
			if (step.action == RebaseAction.SQUASH) {
				hasSquashed = true
				message = step.message ?: message
			}
			if (steps.getOrNull(i + 1)?.action !in SQUASHING) {
				if (hasSquashed) message?.let { messages[step.commit.hash] = it }
				hasSquashed = false
				message = null
			}
		}
		return messages
	}

	/** Gives JGit the new messages. They are with the state of the rebase, as the app can be closed while it is stopped. */
	private open inner class MessageHandler : InteractiveHandler {
		override fun prepareSteps(lines: MutableList<RebaseTodoLine>) = Unit

		override fun modifyCommitMessage(message: String): String {
			val current = repository.readRebaseTodo(REBASE_DONE, false).lastOrNull()?.commit
			return readMessages().entries.firstOrNull { current?.prefixCompare(ObjectId.fromString(it.key)) == 0 }?.value
				?: message.lineSequence().filterNot { it.startsWith("#") }.joinToString("\n").trim()
		}

		private fun readMessages(): Map<String, String> {
			val file = File(repository.directory, REBASE_MESSAGES)
			if (!file.exists()) return emptyMap()
			return file.readLines().associate { line ->
				line.substringBefore(' ') to Base64.decode(line.substringAfter(' ')).decodeToString()
			}
		}
	}

	/** Replaces the steps of JGit, which are to pick the commits of [hashes], with [steps]. */
	private inner class StepsHandler(
		private val steps: List<RebaseStep>,
		private val hashes: Set<String>,
	) : MessageHandler() {
		/** Whether the branch had other commits by then. JGit has picked them as they are. */
		var hasMoved = false
			private set

		override fun prepareSteps(lines: MutableList<RebaseTodoLine>) {
			val expected = hashes.map(ObjectId::fromString)
			if (lines.size != expected.size || lines.any { line -> expected.none { line.commit.prefixCompare(it) == 0 } }) {
				hasMoved = true
				return
			}
			File(repository.directory, REBASE_MESSAGES)
				.writeText(messagesOf(steps).entries.joinToString("") { "${it.key} ${Base64.encodeBytes(it.value.toByteArray())}\n" })
			lines.clear()
			repository.newObjectReader().use { reader ->
				steps.mapTo(lines) { step ->
					RebaseTodoLine(
						when (step.action) {
							RebaseAction.PICK, RebaseAction.DROP -> RebaseTodoLine.Action.PICK
							RebaseAction.REWORD -> RebaseTodoLine.Action.REWORD
							RebaseAction.EDIT -> RebaseTodoLine.Action.EDIT
							RebaseAction.SQUASH -> RebaseTodoLine.Action.SQUASH
							RebaseAction.FIXUP -> RebaseTodoLine.Action.FIXUP
						},
						reader.abbreviate(ObjectId.fromString(step.commit.hash)),
						step.commit.subject,
					)
				}
			}
		}
	}

	/** Changes the message of a commit of the current branch. */
	suspend fun reword(
		hash: String,
		message: String,
		author: GitAuthor? = null,
	): GitResult {
		val id = io { resolveCommit(hash) }
		val isDone =
			io {
				stashes.alone {
					if (id != repository.resolve(Constants.HEAD)) return@alone false
					checkCanBegin()
					replaceHead(repository, message, identityOf(author), expected = id)
					true
				}
			}
		if (isDone) return GitResult.Done
		return rebaseInteractively(
			rebaseSteps(id.name).map { if (it.commit.hash == id.name) it.copy(action = RebaseAction.REWORD, message = message) else it },
		)
	}

	suspend fun dropCommits(hashes: Set<String>): GitResult =
		editCommits(fullNamesOf(hashes)) { it.copy(action = RebaseAction.DROP) }

	/** Puts commits into the oldest of them, with [message] as that of the result. */
	suspend fun squash(
		hashes: Set<String>,
		message: String,
	): GitResult {
		val names = fullNamesOf(hashes)
		val (chosen, others) = rebaseSteps(oldestOf(names)).partition { it.commit.hash in names }
		require(chosen.size > 1) { "Nothing to squash" }
		val group = chosen.mapIndexed { i, step -> if (i == 0) step else step.copy(action = RebaseAction.SQUASH, message = message) }
		return rebaseInteractively(group + others)
	}

	private suspend fun fullNamesOf(revisions: Set<String>): Set<String> = io { revisions.mapTo(LinkedHashSet()) { resolveCommit(it).name } }

	private suspend fun editCommits(
		hashes: Set<String>,
		edit: (RebaseStep) -> RebaseStep,
	): GitResult = rebaseInteractively(rebaseSteps(oldestOf(hashes)).map { if (it.commit.hash in hashes) edit(it) else it })

	private suspend fun oldestOf(hashes: Set<String>): String =
		io {
			RevWalk(repository).use { walk ->
				val commits = hashes.map { walk.parseCommit(resolveCommit(it)) }
				val oldest = commits.firstOrNull { candidate -> commits.all { walk.isMergedInto(candidate, it) } }
				// They are on different branches
				(oldest ?: throw GitException.CannotEditHistory(commits.first().name)).name
			}
		}

	/** Applies commits on top of the current branch, the oldest first. */
	suspend fun cherryPick(revisions: List<String>): GitResult = applyEach(GitSequence.Kind.PICK, revisions)

	private fun pickOne(id: ObjectId): GitResult {
		val command = git.cherryPick().include(id)
		RevWalk(repository).use { if (it.parseCommit(id).parentCount > 1) command.setMainlineParentNumber(1) }
		val result = command.call()
		return when (result.status) {
			CherryPickResult.CherryPickStatus.CONFLICTING -> stoppedWithConflicts()
			CherryPickResult.CherryPickStatus.FAILED -> GitResult.LocalChanges(result.failingPaths.keys.toList())
			else -> GitResult.Done
		}
	}

	/** Adds commits that undo others, in the order of [revisions]. */
	suspend fun revert(revisions: List<String>): GitResult = applyEach(GitSequence.Kind.REVERT, revisions)

	private fun revertOne(id: ObjectId): GitResult {
		val command = git.revert().include(id)
		if (command.call() != null) return GitResult.Done
		val failing = command.failingResult?.failingPaths.orEmpty()
		return if (failing.isEmpty()) stoppedWithConflicts() else GitResult.LocalChanges(failing.keys.toList())
	}

	private suspend fun applyEach(
		kind: GitSequence.Kind,
		revisions: List<String>,
	): GitResult =
		io {
			stashes.alone {
				checkCanBegin()
				// All before the first, as `HEAD~1` is another commit after it
				val commits = revisions.map(::resolveCommit)
				if (kind == GitSequence.Kind.REVERT) {
					RevWalk(repository).use { walk ->
						commits.firstOrNull { walk.parseCommit(it).parentCount != 1 }?.let { throw GitException.CannotRevert(it.name) }
					}
				}
				apply(kind, commits, start = resolveCommit(Constants.HEAD))
			}
		}

	/** Applies [commits] until one stops. Those after one with conflicts wait for [continueOperation]. */
	private fun apply(
		kind: GitSequence.Kind,
		commits: List<ObjectId>,
		start: ObjectId,
	): GitResult {
		sequence.clear()
		for ((i, commit) in commits.withIndex()) {
			val head = resolveCommit(Constants.HEAD)
			val result = if (kind == GitSequence.Kind.PICK) pickOne(commit) else revertOne(commit)
			if (result == GitResult.Done) continue
			if (result is GitResult.Conflicts) sequence.write(GitSequence.Entry(kind, start, head, commit, commits.drop(i + 1)))
			return result
		}
		return GitResult.Done
	}

	/** Applies the commits that wait, once the one before them is committed. */
	private fun applyWaiting(): GitResult? {
		val entry = sequence.afterCommit()
		sequence.clear()
		return entry?.let { apply(it.kind, it.waiting, it.start) }
	}

	/** Moves the current branch to a commit. If [expected] is given, only if that is still checked out. */
	suspend fun reset(
		revision: String,
		mode: ResetMode,
		expected: GitHead? = null,
	) {
		io {
			stashes.alone {
				val head = head()
				if (expected != null && expected != head) throw GitException.HeadChanged()
				resetTo(resolveCommit(revision), mode, head)
				// A reset ends a cherry-pick or a revert
				if (operationState() == GitOperationState.NONE) sequence.clear()
			}
		}
	}

	/**
	 * As JGit does it, but that moves the branch before it finds that the index is locked. Git itself can check
	 * something else out at any time, so only the branch of [from] is moved, and only from the commit of it.
	 */
	internal fun resetTo(
		commit: ObjectId,
		mode: ResetMode,
		from: GitHead,
	) {
		val head = from.commit?.let(ObjectId::fromString)
		val branch = from.branch ?: Constants.HEAD
		if (mode == ResetMode.SOFT) {
			moveHead(head, commit, "reset", branch)
			repository.writeOrigHead(head)
			return
		}
		val index = repository.lockDirCache()
		try {
			val tree = RevWalk(repository).use { it.parseCommit(commit).tree }
			moveHead(head, commit, "reset", branch)
			try {
				if (mode == ResetMode.HARD) {
					DirCacheCheckout(repository, index, tree).apply { setFailOnConflict(false) }.checkout()
				} else {
					stage(tree, index)
				}
			} catch (e: Throwable) {
				if (head != null) runCatching { moveBack(branch, commit, head) }.onFailure(e::addSuppressed)
				throw e
			}
		} finally {
			index.unlock()
		}
		repository.writeOrigHead(head)
		// A rebase goes on after it
		if (operationState() != GitOperationState.REBASING) clearOperationState()
	}

	/** Writes [tree] to [index]. What is the same keeps what is known of its file, which is not read again then. */
	private fun stage(
		tree: RevTree,
		index: DirCache,
	) {
		val builder = index.builder()
		TreeWalk(repository).use { walk ->
			walk.addTree(tree)
			walk.addTree(DirCacheIterator(index))
			walk.isRecursive = true
			while (walk.next()) {
				val file = walk.getTree(0, AbstractTreeIterator::class.java) ?: continue
				val staged = walk.getTree(1, DirCacheIterator::class.java)?.takeIf { it.idEqual(file) }?.dirCacheEntry
				builder.add(
					DirCacheEntry(walk.rawPath).apply {
						fileMode = file.entryFileMode
						setObjectId(file.entryObjectId)
						if (staged != null) {
							setLastModified(staged.lastModifiedInstant)
							length = staged.length
						}
					},
				)
			}
		}
		if (!builder.commit()) throw IOException("The index could not be written")
	}

	/**
	 * Goes on with what stopped, after the conflicts are resolved. A merge goes on with a commit, and picking
	 * several commits goes on with the others, also if the one that stopped is committed already.
	 */
	suspend fun continueOperation(
		message: String? = null,
		author: GitAuthor? = null,
	): GitResult =
		io {
			stashes.alone {
				val conflicts = conflictingPaths()
				if (conflicts.isNotEmpty()) throw GitException.UnresolvedConflicts(conflicts)
				checkSignature()
				when (operationState()) {
					GitOperationState.NONE -> {
						applyWaiting() ?: GitResult.UpToDate
					}

					GitOperationState.REBASING -> {
						git.add().setUpdate(true).addFilepattern(".").call()
						if (File(repository.directory, STOPPED_FOR_EDIT).exists() && stagedPaths().isNotEmpty()) amendHead(author)
						stashes.restorePending(continueRebase(RebaseCommand.Operation.CONTINUE))
					}

					else -> {
						val picked = repository.readCherryPickHead()
						val committer = identityOf(author)
						val pickedAuthor = picked?.let { id -> RevWalk(repository).use { it.parseCommit(id).authorIdent } }
						git
							.commit()
							.setMessage(message ?: preparedMessage().orEmpty())
							.setAuthor(pickedAuthor ?: committer)
							.setCommitter(committer)
							.setAllowEmpty(true)
							.call()
						applyWaiting() ?: GitResult.Done
					}
				}
			}
		}

	/** Puts what is staged into the commit that a rebase stopped at. JGit would stop there once more. */
	private fun amendHead(author: GitAuthor?) {
		val head = RevWalk(repository).use { it.parseCommit(resolveCommit(Constants.HEAD)) }
		git
			.commit()
			.setAmend(true)
			.setMessage(head.fullMessage)
			.setCommitter(identityOf(author))
			.call()
	}

	private fun continueRebase(operation: RebaseCommand.Operation): GitResult {
		val command = git.rebase()
		// Continuing the steps that are left needs a handler too
		command.runInteractively(MessageHandler())
		val result = command.setOperation(operation).call()
		// Nothing is left of the commit once its conflicts are resolved, so it is left out, as git does
		if (result.status == RebaseResult.Status.NOTHING_TO_COMMIT) return continueRebase(RebaseCommand.Operation.SKIP)
		return resultOf(result)
	}

	/** Leaves out the commit at which a rebase stopped. If [stop] is given, only if it still is at that one. See [GitStatus.stop]. */
	suspend fun skip(stop: String? = null): GitResult =
		io {
			stashes.alone {
				if (stop != null && stop != rebaseStop()) throw GitException.RebaseMoved()
				checkSignature()
				stashes.restorePending(continueRebase(RebaseCommand.Operation.SKIP))
			}
		}

	/** Takes back what was done since the operation that stopped began. [GitResult.UpToDate] if there is none. */
	suspend fun abort(): GitResult =
		io {
			stashes.alone {
				when (operationState()) {
					GitOperationState.NONE -> {
						sequence.clear()
						// Changes that are still stashed are not of an operation that ends here
						return@alone GitResult.UpToDate
					}

					GitOperationState.REBASING -> {
						git.rebase().setOperation(RebaseCommand.Operation.ABORT).call()
					}

					else -> {
						// Only what the operation changed, as other files can have local changes or be staged by the user
						val changed = pathsOfOperation()
						val before = sequence.ofStopped()
						restoreToHead((stagedPaths() + conflictingPaths()).filter { it in changed }, deleteAdded = true)
						// Those that were applied before it. They are known as long as the branch is at them
						if (before != null && before.start != before.head) {
							val result = dropAll(before.head, before.start)
							if (result != GitResult.Done) return@alone result
						}
						// Last, so that it can be aborted again if any of that failed
						clearOperationState()
					}
				}
				sequence.clear()
				stashes.restorePending(GitResult.Done)
			}
		}

	/** The files that a merge, cherry-pick or revert which is not finished changes in the last commit. */
	private fun pathsOfOperation(): Set<String> =
		RevWalk(repository).use { walk ->
			val head = resolveCommit(Constants.HEAD)
			val picked = repository.readCherryPickHead()
			val stopped = picked ?: repository.readRevertHead()
			if (stopped != null) {
				val commit = walk.parseCommit(stopped)
				val before = if (commit.parentCount == 0) null else walk.parseCommit(commit.getParent(0)).tree
				// What the last commit has already is not changed
				return changedPaths(before, commit.tree) intersect changedPaths(if (picked != null) commit.tree else before, walk.parseCommit(head).tree)
			}
			val paths = HashSet<String>()
			for (merged in repository.readMergeHeads() ?: listOfNotNull(squashing.merged())) {
				walk.reset()
				walk.revFilter = RevFilter.MERGE_BASE
				walk.markStart(walk.parseCommit(head))
				walk.markStart(walk.parseCommit(merged))
				val bases = walk.toList().ifEmpty { listOf(null) }
				walk.reset()
				walk.revFilter = RevFilter.ALL
				val tree = walk.parseCommit(merged).tree
				val others = changedPaths(tree, walk.parseCommit(head).tree)
				for (base in bases) paths += changedPaths(base?.let { walk.parseCommit(it).tree }, tree) intersect others
			}
			paths
		}

	private fun changedPaths(
		from: RevTree?,
		to: RevTree,
	): Set<String> =
		TreeWalk(repository).use { walk ->
			walk.isRecursive = true
			if (from == null) walk.addTree(EmptyTreeIterator()) else walk.addTree(from)
			walk.addTree(to)
			walk.filter = TreeFilter.ANY_DIFF
			generateSequence { if (walk.next()) walk.pathString else null }.toSet()
		}

	/** The message that git suggests for the commit of a merge, cherry-pick or revert. */
	suspend fun suggestedMessage(): String? = io { preparedMessage() }

	private fun preparedMessage(): String? =
		(repository.readMergeCommitMsg() ?: repository.readSquashCommitMsg())
			?.lineSequence()
			?.filterNot { it.startsWith("#") }
			?.joinToString("\n")
			?.trim()
			?.ifEmpty { null }

	private companion object {
		/** The file that is there while an interactive rebase waits for a commit to be edited. */
		const val STOPPED_FOR_EDIT = "rebase-merge/amend"

		/** The steps that an interactive rebase has done, the current one last. */
		const val REBASE_DONE = "rebase-merge/done"

		/** Ours, deleted by JGit together with the rest when the rebase ends. */
		const val REBASE_MESSAGES = "rebase-merge/androidide-messages"
		val SQUASHING = setOf(RebaseAction.SQUASH, RebaseAction.FIXUP)
	}
}
