package dev.mutwakil.androidide.filetree

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The files of [project] as a tree. Only the directories that are open are read. */
class FileTree(
	val project: File,
	view: FileTreeView,
	labels: FileTreeLabels = FileTreeLabels(),
	private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
	private val readers =
		mapOf(
			FileTreeView.ANDROID to AndroidViewReader(project, labels),
			FileTreeView.PROJECT to ProjectViewReader(project),
		)
	private val mutex = Mutex()
	private val isRefreshWaiting = AtomicBoolean()

	/** The [places][FileTreeNode.places] that are open. */
	private val expanded = HashSet<String>()
	private val wereShown = HashSet<FileTreeView>()

	/** The nodes below those that were read, by their id. */
	private val read = HashMap<String, List<FileTreeNode>>()
	private var roots: List<FileTreeNode>? = null

	private val _view = MutableStateFlow(view)
	val view: StateFlow<FileTreeView> = _view.asStateFlow()

	private val _rows = MutableStateFlow<FileTreeRows?>(null)

	/** The lines to show from top to bottom, or null before they were read. */
	val rows: StateFlow<FileTreeRows?> = _rows.asStateFlow()

	private val _loading = MutableStateFlow(emptySet<String>())

	/** The ids of the nodes that are being opened, and [WHOLE] while the view changes. */
	val loading: StateFlow<Set<String>> = _loading.asStateFlow()

	suspend fun show(view: FileTreeView) =
		loading(WHOLE) {
			change {
				if (_view.value != view) {
					forget()
					_view.value = view
				}
			}
		}

	/** Reads the open directories again. Calls that come while another one waits for its turn do nothing. */
	suspend fun refresh() {
		if (!isRefreshWaiting.compareAndSet(false, true)) return
		var hasBegun = false
		try {
			change {
				hasBegun = true
				isRefreshWaiting.set(false)
				forget()
			}
		} finally {
			if (!hasBegun) isRefreshWaiting.set(false)
		}
	}

	/** Opens or closes [node]. Nodes below it that are the only one at their place are opened with it. */
	suspend fun toggle(node: FileTreeNode) =
		loading(node.id) {
			change {
				if (isOpen(node)) {
					close(node)
					return@change
				}
				var next: FileTreeNode? = node
				while (next != null && next.isExpandable) {
					open(next)
					// It can have changed while it was closed, and so can what is open below it
					forget(next)
					next = childrenOf(next).singleOrNull()
				}
			}
		}

	/** How many calls are opening each of the nodes in [loading]. */
	private val loadingCalls = HashMap<String, Int>()

	private fun count(
		id: String,
		change: Int,
	) = synchronized(loadingCalls) {
		val calls = (loadingCalls[id] ?: 0) + change
		if (calls == 0) loadingCalls -= id else loadingCalls[id] = calls
		_loading.value = loadingCalls.keys.toSet()
	}

	private suspend fun loading(
		id: String,
		action: suspend () -> Unit,
	) {
		count(id, 1)
		try {
			action()
		} finally {
			count(id, -1)
		}
	}

	suspend fun collapseAll() = change { expanded.clear() }

	/**
	 * Reads the tree again and opens it down to [file].
	 *
	 * @return the id of its node, or null if the current view does not show it.
	 */
	suspend fun reveal(file: File): String? {
		var id: String? = null
		change {
			forget()
			val path = pathTo(file, readRoots()) ?: return@change
			path.dropLast(1).forEach(::open)
			id = path.last().id
		}
		return id
	}

	private fun pathTo(
		file: File,
		nodes: List<FileTreeNode>,
	): List<FileTreeNode>? {
		for (node in nodes) {
			if (node.file == file) return listOf(node)
			if (!node.isExpandable || node.covers.none { file.startsWith(it) }) continue
			pathTo(file, childrenOf(node))?.let { return listOf(node) + it }
		}
		return null
	}

	private suspend fun change(action: () -> Unit) =
		withContext(dispatcher) {
			mutex.withLock {
				action()
				val rows = FileTreeRows(readRows())
				if (!rows.hasSameAs(_rows.value)) _rows.value = rows
			}
		}

	private fun isOpen(node: FileTreeNode) = node.places.own.any { it in expanded }

	private fun open(node: FileTreeNode) {
		expanded += node.places.own
		expanded += node.places.above
	}

	private fun close(node: FileTreeNode) {
		expanded -= node.places.own.toSet()
		expanded -= node.places.above.toSet()
	}

	private fun forget(node: FileTreeNode) {
		read.remove(node.id)?.forEach(::forget)
	}

	private fun forget() {
		roots = null
		read.clear()
	}

	private fun readRoots(): List<FileTreeNode> =
		roots ?: readers.getValue(_view.value).roots().also {
			roots = it
			if (wereShown.add(_view.value)) it.firstOrNull()?.let(::open)
		}

	private fun childrenOf(node: FileTreeNode) = read.getOrPut(node.id) { node.children() }

	private fun readRows(): List<FileTreeRow> =
		buildList {
			fun add(
				nodes: List<FileTreeNode>,
				depth: Int,
			) {
				for (node in nodes) {
					val isExpanded = node.isExpandable && isOpen(node)
					add(FileTreeRow(node, depth, isExpanded))
					if (isExpanded) add(childrenOf(node), depth + 1)
				}
			}
			add(readRoots(), 0)
		}

	companion object {
		/** Stands for the whole tree, and is the id of no node. */
		const val WHOLE = ""
	}
}
