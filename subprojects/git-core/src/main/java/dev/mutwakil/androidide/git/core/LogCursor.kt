package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.graph.GraphBuilder
import dev.mutwakil.androidide.git.core.models.GitRef
import dev.mutwakil.androidide.git.core.models.LogEntry
import dev.mutwakil.androidide.git.core.models.LogQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import java.io.Closeable

/** Reads the commits of a log bit by bit, as the user scrolls to them. */
class LogCursor internal constructor(
	private val walk: RevWalk,
	private val query: LogQuery,
	private val refs: Map<ObjectId, List<GitRef>>,
	private val unpushed: Set<ObjectId>,
) : Closeable {
	private val graph = if (query.isFiltered) null else GraphBuilder()
	private val mutex = Mutex()

	@Volatile
	private var closed = false

	/** Whether there are no more commits. */
	@Volatile
	var isAtEnd = false
		private set

	/** Commits that were read and not returned yet, as the caller was cancelled. */
	private val unread = ArrayList<LogEntry>()

	/** The next commits, up to [count] of them. If it is cancelled, the next call returns the same ones. */
	suspend fun next(count: Int): List<LogEntry> =
		try {
			mutex.withLock {
				val hasMore = withContext(Dispatchers.IO) { read(count) }
				// Here, as a result of withContext is lost if the caller is cancelled meanwhile
				val entries = unread.take(count)
				unread.subList(0, entries.size).clear()
				isAtEnd = !hasMore && unread.isEmpty()
				entries
			}
		} finally {
			if (closed) closeWalk()
		}

	/** Reads until [unread] has [count] commits. Returns false if there are no more. */
	private suspend fun read(count: Int): Boolean {
		while (unread.size < count) {
			currentCoroutineContext().ensureActive()
			if (closed) return false
			val commit = walk.next() ?: return false
			if (matches(commit)) unread += entryOf(commit)
			commit.disposeBody()
		}
		return true
	}

	private fun entryOf(commit: RevCommit): LogEntry =
		LogEntry(
			commit = commit.toGitCommit(hasBeenPushed = commit.id !in unpushed),
			refs = refs[commit.id].orEmpty(),
			graph = graph?.add(commit.name, commit.parents.map { it.name }),
		)

	private fun matches(commit: RevCommit): Boolean {
		val since = query.since
		if (since != null && commit.commitTime * 1000L < since) return false
		if (query.author.isNotBlank()) {
			val author = commit.authorIdent
			if (!author.name.contains(query.author, ignoreCase = true) &&
				!author.emailAddress.contains(query.author, ignoreCase = true)
			) {
				return false
			}
		}
		val text = query.text.trim()
		return text.isEmpty() || commit.fullMessage.contains(text, ignoreCase = true) || commit.name.startsWith(text, ignoreCase = true)
	}

	/** Ends the reading. Commits that are being read at the moment are the last ones. */
	override fun close() {
		closed = true
		closeWalk()
	}

	private fun closeWalk() {
		// Whoever is reading closes it after that
		if (!mutex.tryLock()) return
		try {
			walk.close()
		} finally {
			mutex.unlock()
		}
	}
}
