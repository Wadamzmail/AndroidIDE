package dev.mutwakil.androidide.git

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.file.FileCreationEvent
import dev.mutwakil.androidide.eventbus.events.file.FileDeletionEvent
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import dev.mutwakil.androidide.events.ListProjectFilesRequestEvent
import dev.mutwakil.androidide.git.GitUiState.Availability
import dev.mutwakil.androidide.git.core.ConflictFile
import dev.mutwakil.androidide.git.core.DiffBuilder
import dev.mutwakil.androidide.git.core.GitCredentials
import dev.mutwakil.androidide.git.core.GitCredentialsManager
import dev.mutwakil.androidide.git.core.GitException
import dev.mutwakil.androidide.git.core.GitIdentity
import dev.mutwakil.androidide.git.core.GitRepository
import dev.mutwakil.androidide.git.core.GitRepositoryManager
import dev.mutwakil.androidide.git.core.GitRepositoryWatcher
import dev.mutwakil.androidide.git.core.GitWorkTree.ConflictSide
import dev.mutwakil.androidide.git.core.LogCursor
import dev.mutwakil.androidide.git.core.PushOutcome
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.CheckoutMode
import dev.mutwakil.androidide.git.core.models.CommitRequest
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.FileRevision
import dev.mutwakil.androidide.git.core.models.GitAuthor
import dev.mutwakil.androidide.git.core.models.GitBranch
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitHead
import dev.mutwakil.androidide.git.core.models.GitOperationState
import dev.mutwakil.androidide.git.core.models.GitProgress
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.GitStash
import dev.mutwakil.androidide.git.core.models.GitVersion
import dev.mutwakil.androidide.git.core.models.LogEntry
import dev.mutwakil.androidide.git.core.models.LogQuery
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.PushRequest
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.ResetMode
import dev.mutwakil.androidide.preferences.internal.GitPreferences
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.isNetworkConnected
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.lib.Constants
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.io.File

/**
 * The state of the git tool window, and what the user can do in it.
 *
 * Whatever changes the repository runs in [runner], off the main thread and one after the other. Reading is
 * off the main thread too, as the functions of [GitRepository] see to that.
 */
class GitViewModel(
	private val runner: GitTaskRunner,
	private val credentials: GitCredentialsManager,
	private val projectDir: () -> File? = {
		IProjectManager
			.getInstance()
			.projectDirPath
			?.takeIf { it.isNotBlank() }
			?.let(::File)
	},
	private val isNetworkConnected: () -> Boolean = { BaseApplication.baseInstance.isNetworkConnected() },
	private val author: () -> GitAuthor? = {
		val name = GitPreferences.userName
		val email = GitPreferences.userEmail
		if (name.isNullOrBlank() || email.isNullOrBlank()) null else GitAuthor(name, email)
	},
) : ViewModel() {
	private companion object {
		val log = LoggerFactory.getLogger(GitViewModel::class.java)
		const val LOG_PAGE = 100
	}

	private val _state = MutableStateFlow(GitUiState())
	val state: StateFlow<GitUiState> = _state.asStateFlow()

	private val _log = MutableStateFlow(LogUiState())
	val logState: StateFlow<LogUiState> = _log.asStateFlow()

	private val _draft = MutableStateFlow(CommitDraft())
	val draft: StateFlow<CommitDraft> = _draft.asStateFlow()

	private val _tab = MutableStateFlow(GitTab.COMMIT)
	val tab: StateFlow<GitTab> = _tab.asStateFlow()

	fun show(tab: GitTab) {
		_tab.value = tab
	}

	private val _dialogs = MutableStateFlow<List<GitDialog>>(emptyList())

	/** The open dialogs, the topmost one last. */
	val dialogs: StateFlow<List<GitDialog>> = _dialogs.asStateFlow()

	private val _watermark = MutableStateFlow(true)
	private val watermarkWrites = Mutex()

	/** The number of the last choice for the watermark, as two of them can be the same while others were between them. */
	private var watermarkChoice = 0

	/** The choice that was written last, or could not be. */
	private var watermarkDone = 0

	/** Whether commits of this project mention the IDE, as long as the preferences allow it. */
	val watermark: StateFlow<Boolean> = _watermark.asStateFlow()

	private val _events = Channel<GitEvent>(Channel.BUFFERED)
	val events = _events.receiveAsFlow()

	private val _filesChanged = Channel<Unit>(Channel.CONFLATED)

	/** Tells that an operation may have changed files that are open in the editor. */
	val filesChanged = _filesChanged.receiveAsFlow()

	val task = runner.running
	val console = runner.console

	/**
	 * Writes what is only in the editor yet to the disk. Returns whether all of it is there. As long as there is a
	 * project, nothing that needs the files is done without this. What goes on after that has none to save.
	 */
	@Volatile
	var saveFiles: (suspend () -> Boolean)? = null

	@Volatile
	private var isClosed = false

	private suspend fun areFilesSaved(): Boolean = saveFiles?.invoke() ?: isClosed

	@Volatile
	private var repository: GitRepository? = null
	private var watcher: GitRepositoryWatcher? = null
	private var fingerprint: String? = null

	private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
	private var logCursor: LogCursor? = null
	private var logJob: Job? = null
	private var detailsJob: Job? = null
	private var isLogShown = false

	init {
		EventBus.getDefault().register(this)
		viewModelScope.launch {
			for (request in refreshRequests) load()
		}
		refresh()
	}

	override fun onCleared() {
		super.onCleared()
		EventBus.getDefault().unregister(this)
		isClosed = true
		saveFiles = null
		closeRepository()
	}

	// Loading

	/** Reads the state of the repository again, soon. */
	fun refresh() {
		refreshRequests.trySend(Unit)
	}

	/** Opens the repository of the project that is open now, if it is another one. */
	private suspend fun openRepository() {
		val dir = projectDir()
		val current = repository
		if (current != null && dir != null && isIn(current, dir)) return

		closeRepository()
		var failure: Exception? = null
		val opened =
			try {
				dir?.let { GitRepositoryManager.openRepository(it) }
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				log.error("Failed to open the repository of {}", dir, e)
				failure = e
				null
			}
		if (current != null) forgetRepository()
		repository = opened
		fingerprint = null
		if (opened == null) {
			// Only without one the user can create one
			_state.value = failure?.let { GitUiState(Availability.FAILED, error = it.message ?: it.toString()) } ?: GitUiState(Availability.NO_REPOSITORY)
			_log.value = LogUiState()
			return
		}
		_watermark.value =
			try {
				opened.isCommitWatermarkEnabled()
			} catch (e: CancellationException) {
				// Nothing would close the watcher
				throw e
			} catch (e: Exception) {
				log.warn("Failed to read whether commits get a watermark", e)
				true
			}
		watcher = opened.createWatcher(viewModelScope) { refresh() }.also { it.start() }
		offerUnrestored(opened)
	}

	/** What was shown, typed and asked is of the repository before, and must not be done in the next one. */
	private fun forgetRepository() {
		synchronized(_dialogs) { _dialogs.update { dialogs -> dialogs.filter { it is GitDialog.Failure } } }
		_draft.update { CommitDraft(signOff = it.signOff) }
		_state.value = GitUiState()
		detailsJob?.cancel()
		_log.value = LogUiState()
	}

	/** Asks once whether to restore changes that were stashed for an operation, if the app was closed during it. */
	private suspend fun offerUnrestored(repo: GitRepository) {
		val stash =
			try {
				repo.stashes.unrestored()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				log.warn("Failed to look for changes that were not restored", e)
				null
			} ?: return
		// It is asked again the next time if there is no answer, or if the changes cannot be restored
		fun forget() {
			viewModelScope.launch {
				query { stashes.forgetUnrestored(stash.hash) }
				refresh()
			}
		}
		repo.show(
			GitDialog.Confirm(
				UiText(R.string.git_stash),
				UiText(R.string.git_stash_unrestored, stash.message),
				UiText(R.string.git_stash_pop),
				action = { if (repo.isOpen()) applyStash(stash, drop = true) },
				decline = { if (repo.isOpen()) forget() },
			),
		)
	}

	private suspend fun isIn(
		repo: GitRepository,
		dir: File,
	): Boolean =
		withContext(Dispatchers.IO) {
			repo.gitDir.exists() &&
				dir.canonicalFile.startsWith(repo.rootDir.canonicalFile) &&
				// A directory in it can have a repository of its own
				GitRepositoryManager.gitDirOf(dir)?.canonicalFile == repo.gitDir.canonicalFile
		}

	private fun closeRepository() {
		watcher?.close()
		watcher = null
		logJob?.cancel()
		val cursor = logCursor
		logCursor = null
		val closing = repository
		repository = null
		// An operation can still be at work in it
		runner.afterAll {
			withContext(Dispatchers.IO) {
				cursor?.close()
				closing?.close()
			}
		}
	}

	private suspend fun load() {
		try {
			openRepository()
			val repo = repository ?: return
			val status = repo.getStatus()
			val branch = repo.branches.current()
			val head = if (hasCommits(repo)) repo.history.commit("HEAD").hash else null
			val known = (status.changes + status.untracked).mapTo(HashSet()) { it.path }
			_draft.update { draft -> draft.copy(checked = draft.checked.filterTo(LinkedHashSet()) { it in known }) }
			_state.update { it.copy(availability = Availability.READY, status = status, branch = branch, head = head, error = null) }
			// The next commit ends the operation, and it cannot be taken back in the window while it goes on
			if (status.state != GitOperationState.NONE && _draft.value.amend) setAmend(false)

			refreshWatermark(repo)

			val newFingerprint = repo.history.fingerprint()
			if (newFingerprint == fingerprint) return
			val branches = repo.branches.list()
			val recent = repo.branches.recent()
			val tags = repo.branches.tags()
			val remotes = repo.remotes.list()
			val stashes = repo.stashes.list()
			if (repository !== repo) return
			_state.update {
				it.copy(
					branches = branches,
					recentBranches = recent,
					tags = tags,
					remotes = remotes,
					stashes = stashes,
					// Closed for good once it is not in the list, or a later one could get its key
					openStash = stashes.firstOrNull { stash -> stash.key == it.openStash?.key },
				)
			}
			fingerprint = newFingerprint
			if (isLogShown) reloadLog()
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.error("Failed to read the state of the repository", e)
			// Never shown as a project without a repository, where the user could create another one
			if (repository != null) _state.update { it.copy(availability = Availability.READY, error = e.message ?: e.toString()) }
		}
	}

	private suspend fun hasCommits(repo: GitRepository): Boolean =
		try {
			repo.history.commit("HEAD")
			true
		} catch (_: GitException.UnknownRevision) {
			false
		}

	/**
	 * Reads something for a dialog. The caller shows the failure.
	 *
	 * @param readsFiles Whether open files are to be saved before, as it reads them from the disk.
	 */
	suspend fun <T> query(
		readsFiles: Boolean = false,
		block: suspend GitRepository.() -> T,
	): Result<T> {
		val repo = repository ?: return Result.failure(IllegalStateException("No repository"))
		return try {
			if (readsFiles && !areFilesSaved()) throw FilesNotSaved()
			Result.success(repo.block())
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.warn("Failed to read from the repository", e)
			Result.failure(e)
		}
	}

	private class FilesNotSaved : Exception("Open files could not be saved")

	fun fileOf(path: String): File? = repository?.let { File(it.rootDir, path) }

	fun isRoot(file: File) = repository?.rootDir == file

	/** The types of the files that are not as in the last commit. */
	val changedFiles: Flow<Map<File, ChangeType>> =
		state
			.map { it.status }
			.distinctUntilChanged()
			.map { status ->
				val root = repository?.rootDir ?: return@map emptyMap()
				// What is on the disk goes before what is staged, and conflicts before all
				(status.staged + status.unstaged + status.untracked + status.conflicted).associate { File(root, it.path) to it.type }
			}.flowOn(Dispatchers.Default)

	/** The path of [file] in the repository, or null if it is not in it. */
	fun pathOf(file: File): String? =
		repository
			?.rootDir
			?.let { root -> file.toRelativeStringOrNull(root) }

	private fun File.toRelativeStringOrNull(root: File): String? =
		relativeToOrNull(root)?.invariantSeparatorsPath?.takeIf { it.isNotEmpty() && it != ".." && !it.startsWith("../") }

	// Log

	/** Loads the log when it is shown first. */
	fun showLog() {
		if (isLogShown) return
		isLogShown = true
		reloadLog()
	}

	fun setLogQuery(query: LogQuery) {
		if (query == _log.value.query) return
		_log.update { LogUiState(query = query) }
		isLogShown = true
		reloadLog()
	}

	fun reloadLog() {
		logJob?.cancel()
		logJob =
			viewModelScope.launch {
				val wanted = maxOf(LOG_PAGE, _log.value.entries.size)
				_log.update { it.copy(isLoading = true, error = null) }
				readLog {
					val old = logCursor
					logCursor = null
					withContext(Dispatchers.IO) { old?.close() }
					val repo = repository ?: return@readLog emptyList()
					val cursor = repo.history.openLog(_log.value.query)
					logCursor = cursor
					cursor.next(wanted)
				}
				val hashes = _log.value.entries.mapTo(HashSet()) { it.commit.hash }
				_log.update { log ->
					val selection = log.selection.filter { it in hashes }
					log.copy(selection = selection, details = log.details?.takeIf { it.commit.hash in selection })
				}
			}
	}

	fun loadMoreLog() {
		if (logJob?.isActive == true || _log.value.isAtEnd) return
		val cursor = logCursor ?: return
		logJob =
			viewModelScope.launch {
				_log.update { it.copy(isLoading = true) }
				readLog { _log.value.entries + cursor.next(LOG_PAGE) }
			}
	}

	private suspend fun readLog(read: suspend () -> List<LogEntry>) {
		try {
			val entries = read()
			_log.update { it.copy(entries = entries, isLoading = false, isAtEnd = logCursor?.isAtEnd != false) }
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.error("Failed to read the log", e)
			_log.update { it.copy(isLoading = false, isAtEnd = true, error = e.message ?: e.toString()) }
		}
	}

	/** Selects a commit, or with [toggle] adds it to the selected ones or takes it out. */
	fun selectCommit(
		commit: GitCommit,
		toggle: Boolean = false,
	) {
		_log.update { log ->
			val selection =
				when {
					!toggle -> listOf(commit.hash)
					commit.hash in log.selection -> log.selection - commit.hash
					else -> log.selection + commit.hash
				}
			// Not those of another commit until its own are read
			log.copy(selection = selection, details = log.details?.takeIf { it.commit.hash == selection.singleOrNull() })
		}
		loadDetails()
	}

	/** Selects the commit after [commit] too, so that taps select more of them from then on. */
	fun selectNext(commit: GitCommit) {
		val entries = _log.value.entries
		val next = entries.getOrNull(entries.indexOfFirst { it.commit.hash == commit.hash } + 1)?.commit ?: return
		_log.update { it.copy(selection = listOf(commit.hash, next.hash), details = null) }
	}

	fun clearSelection() {
		detailsJob?.cancel()
		_log.update { it.copy(selection = emptyList(), details = null) }
	}

	private fun loadDetails() {
		detailsJob?.cancel()
		val commit =
			_log.value.selected
				.singleOrNull()
				?.commit
		if (commit == null) {
			_log.update { it.copy(details = null) }
			return
		}
		detailsJob =
			viewModelScope.launch {
				val details =
					query {
						val parent = history.parentOf(commit.hash)
						CommitDetails(commit, parent, history.changes(parent, GitVersion.Commit(commit.hash)))
					}
				// Another one can be selected by now
				_log.update { if (it.selection.singleOrNull() == commit.hash) it.copy(details = details.getOrNull()) else it }
			}
	}

	// Dialogs and messages

	fun open(dialog: GitDialog) {
		_dialogs.update { it + dialog }
		when (dialog) {
			is GitDialog.Diff -> loadDiff(dialog)
			is GitDialog.MergeEditor -> loadConflicts(dialog)
			else -> Unit
		}
	}

	fun close(dialog: GitDialog) = _dialogs.update { it - dialog }

	/** Opens a [dialog] of this repository, unless another one is open by now. */
	private fun GitRepository.show(dialog: GitDialog) = synchronized(_dialogs) { if (isOpen()) open(dialog) }

	private fun GitRepository.isOpen(): Boolean = repository === this

	private fun tell(
		id: Int,
		vararg args: Any,
	) {
		val text = UiText(id, args.toList())
		_events.trySend(GitEvent.Message(text))
	}

	private fun fail(
		title: UiText,
		error: Throwable,
	) {
		log.error("Git operation failed", error)
		runner.print(reasonOf(error), ConsoleLine.Kind.ERROR)
		open(GitDialog.Failure(title, describe(error)))
	}

	fun describe(error: Throwable): UiText =
		when (error) {
			is GitException.UnknownRevision -> UiText(R.string.git_error_unknown_revision, error.revision)
			is GitException.CannotDelete -> UiText(R.string.git_error_cannot_delete, error.file.path)
			is GitException.Locked -> UiText(R.string.git_error_locked, error.file.path)
			is GitException.NothingToCommit -> UiText(R.string.git_error_nothing_to_commit)
			is GitException.UnresolvedConflicts -> UiText(R.string.git_error_unresolved_conflicts, error.paths.joinToString("\n"))
			is GitException.CannotEditHistory -> UiText(R.string.git_error_cannot_edit_history, error.hash.take(8))
			is GitException.CannotRevert -> UiText(R.string.git_error_cannot_revert, error.hash.take(8))
			is GitException.RebaseMoved -> UiText(R.string.git_error_rebase_moved)
			is GitException.HeadChanged -> UiText(R.string.git_error_reset_outdated)
			is FilesNotSaved -> UiText(R.string.git_error_files_not_saved)
			is GitException.FileChanged -> UiText(R.string.git_error_file_changed, error.path)
			is GitException.HistoryMoved -> UiText(R.string.git_error_history_moved)
			is GitException.NoRemote -> UiText(R.string.git_error_no_remote)
			is GitException.SignatureWanted -> UiText(R.string.git_error_signature_wanted)
			is GitException.StashLeft -> UiText(R.string.git_error_stash_left, reasonOf(error), error.stash)
			is GitException.NotRestored -> UiText(R.string.git_error_not_restored, reasonOf(error), error.backup.path)
			is GitException.FilesInTheWay -> UiText(R.string.git_error_files_in_the_way, error.paths.joinToString("\n"))
			is GitException.MoreIsStaged -> UiText(R.string.git_error_more_is_staged, error.paths.joinToString("\n"))
			is GitException.OperationUnfinished -> UiText(R.string.git_error_unfinished)
			is GitException.OtherHost -> UiText(R.string.git_error_other_host, error.remote)
			is GitException.NotEncrypted -> UiText(R.string.git_error_not_encrypted, error.url)
			is GitException.SshNotSupported -> UiText(R.string.git_error_ssh, error.url)
			is GitException.DetachedHead -> UiText(R.string.git_error_detached_head)
			is GitException.FileTooLarge -> UiText(R.string.git_error_file_too_large, error.path)
			else -> UiText(R.string.git_text, reasonOf(error))
		}

	/** The message of the first cause. Those that JGit puts around it only tell what it was doing. */
	private fun reasonOf(error: Throwable): String {
		val cause = generateSequence(error) { it.cause }.take(8).last { it === error || !it.message.isNullOrBlank() }
		return cause.message ?: cause.toString()
	}

	// What dialogs show

	/** Changes what a diff shows, and reads it again if that takes more than what was read. */
	fun changeDiff(
		dialog: GitDialog.Diff,
		change: (DiffState) -> DiffState,
	) {
		val old = dialog.state.value
		val new = change(old)
		dialog.state.value = new
		if (new != old.copy(sideBySide = new.sideBySide)) loadDiff(dialog)
	}

	private fun loadDiff(dialog: GitDialog.Diff) {
		dialog.loading?.cancel()
		dialog.state.update { it.copy(diff = null) }
		val shown = dialog.state.value
		val request = dialog.request
		val change = request.changes[shown.index]
		dialog.loading =
			viewModelScope.launch {
				val diff =
					query(readsFiles = GitVersion.WorkTree in listOf(request.from, request.to)) {
						history.diff(
							path = change.path,
							from = if (change.type == ChangeType.ADDED || change.type == ChangeType.UNTRACKED) GitVersion.Empty else request.from,
							to = request.to,
							oldPath = change.oldPath ?: change.path,
							context = if (shown.wholeFile) DiffBuilder.WHOLE_FILE else 3,
							ignoreWhitespace = shown.ignoreWhitespace,
						)
					}
				dialog.state.update { it.copy(diff = diff) }
			}
	}

	/** Shows what a commit changed in a file. [previous] is the revision before it in the history, if that has one. */
	fun openRevision(
		revision: FileRevision,
		previous: FileRevision?,
	) {
		val repo = repository ?: return
		val commit = revision.commit
		val to = GitVersion.Commit(commit.hash)
		if (previous != null) {
			val oldPath = previous.path.takeIf { it != revision.path }
			val change = FileChange(revision.path, if (oldPath == null) ChangeType.MODIFIED else ChangeType.RENAMED, oldPath)
			open(GitDialog.Diff(DiffRequest(commit.shortHash, listOf(change), 0, GitVersion.Commit(previous.commit.hash), to)))
			return
		}
		viewModelScope.launch {
			// The file begins here, or only the part of its history that was read does
			query {
				val parent = history.parentOf(commit.hash)
				val change = history.changes(parent, to).firstOrNull { it.path == revision.path }
				DiffRequest(commit.shortHash, listOf(change ?: FileChange(revision.path, ChangeType.MODIFIED)), 0, parent, to)
			}.onSuccess { repo.show(GitDialog.Diff(it)) }
				.onFailure { fail(UiText(R.string.git_show_diff), it) }
		}
	}

	/** Reads the conflicts of a file, also again after a failure. */
	fun loadConflicts(dialog: GitDialog.MergeEditor) {
		dialog.state.value = MergeState()
		viewModelScope.launch {
			val text =
				query(readsFiles = true) {
					val bytes = workTree.content(dialog.path)
					// Text in another encoding would be broken when it is written again
					bytes?.decodeToString()?.takeIf { it.encodeToByteArray().contentEquals(bytes) }
				}
			dialog.state.value = MergeState(text.map { it?.let(ConflictFile::parse) }, text.getOrNull())
		}
	}

	/** Keeps these [sides] of a conflict, in this order. */
	fun chooseSides(
		editor: GitDialog.MergeEditor,
		conflict: Int,
		sides: List<ConflictSide>,
	) = editor.state.update { it.copy(choices = it.choices + (conflict to sides)) }

	/** Changes what is done with a commit in a planned rebase, and asks for the message that it needs. */
	fun setRebaseAction(
		editor: GitDialog.RebaseEditor,
		index: Int,
		action: RebaseAction,
	) {
		editor.plan.update { it.withAction(index, action) }
		if (action == RebaseAction.REWORD || action == RebaseAction.SQUASH) editor.editing.value = index
	}

	fun moveRebaseStep(
		editor: GitDialog.RebaseEditor,
		from: Int,
		to: Int,
	) = editor.plan.update { it.move(from, to) }

	/** Ends the editing of a message, and takes it if it is not null. */
	fun setRebaseMessage(
		editor: GitDialog.RebaseEditor,
		message: String?,
	) {
		val index = editor.editing.value ?: return
		if (message != null) editor.plan.update { it.withMessage(index, message) }
		editor.editing.value = null
	}

	// Running operations

	/**
	 * Runs an operation in the background, and reads the state of the repository again after it.
	 *
	 * @param command The git command that does the same, for the console.
	 * @param changesFiles Whether it can change files that are open in the editor, which are saved before.
	 * @param readsFiles Whether open files are to be saved before, as it reads them from the disk.
	 */
	private fun run(
		title: UiText,
		command: String,
		changesFiles: Boolean = false,
		readsFiles: Boolean = changesFiles,
		isCancellable: Boolean = false,
		block: suspend GitRepository.(onProgress: (GitProgress) -> Unit) -> Unit,
	): Job? {
		val repo = repository ?: return null
		return runner.launch(title, command, isCancellable) { onProgress ->
			if (readsFiles && !areFilesSaved()) {
				open(GitDialog.Failure(title, UiText(R.string.git_error_files_not_saved)))
				return@launch
			}
			// Merges and rebases take the author from the configuration of git
			author()?.let(GitIdentity::setDefault)
			val watcher = watcher
			watcher?.pause()
			try {
				repo.block(onProgress)
			} catch (e: CancellationException) {
				tell(R.string.git_cancelled)
				throw e
			} catch (_: GitException.SignatureWanted) {
				repo.confirm(title, UiText(R.string.git_unsigned_message), title) {
					repo.integration.allowUnsigned = true
					run(title, command, changesFiles, readsFiles, isCancellable, block)
				}
			} catch (e: Throwable) {
				// Also an Error, as JGit uses classes that some versions of Android do not have
				fail(title, e)
			} finally {
				watcher?.resume()
				if (changesFiles) _filesChanged.trySend(Unit)
				refresh()
			}
		}
	}

	/** Runs an operation that needs the network. It is run again when the user gave other credentials. */
	private fun runOnline(
		title: UiText,
		command: String,
		changesFiles: Boolean = false,
		given: GitCredentials? = null,
		block: suspend GitRepository.(GitCredentials?, (GitProgress) -> Unit) -> Unit,
	) {
		if (!isNetworkConnected()) {
			open(GitDialog.Failure(title, UiText(R.string.no_internet_connection)))
			return
		}
		run(title, command, changesFiles, isCancellable = !changesFiles) { onProgress ->
			val used = given ?: storedCredentials()
			try {
				block(used, onProgress)
				if (given != null) credentials.saveCredentialsIfNeeded(given.username, given.token)
			} catch (e: GitException.AuthenticationRequired) {
				runner.print(e.message.orEmpty(), ConsoleLine.Kind.ERROR)
				show(
					GitDialog.Credentials(e.rejected, e.server) {
						if (isOpen()) runOnline(title, command, changesFiles, it.copy(server = e.server), block)
					},
				)
			}
		}
	}

	/**
	 * For an operation that changes the branch that is checked out. What it returns runs [block] only if [shown] is
	 * still checked out, as an operation that was launched before, or while the user signed in, can have changed that.
	 * It is what the user saw when asking for it, or when a dialog for it was opened.
	 */
	private fun <T> onShownBranch(
		title: UiText,
		shown: GitHead = _state.value.shown,
		block: suspend GitRepository.(T, (GitProgress) -> Unit) -> Unit,
	): suspend GitRepository.(T, (GitProgress) -> Unit) -> Unit {
		val (branch, head) = shown
		return { argument, onProgress ->
			// Without a branch, only the commit tells where it is
			val isSame = branches.current()?.fullName == branch && (branch != null || head == null || history.commit("HEAD").hash == head)
			if (isSame) block(argument, onProgress) else open(GitDialog.Failure(title, UiText(R.string.git_error_head_moved)))
		}
	}

	/** As [run], for what changes the branch that is checked out and the files. */
	private fun runOnBranch(
		title: UiText,
		command: String,
		shown: GitHead = _state.value.shown,
		block: suspend GitRepository.() -> Unit,
	) {
		val guarded = onShownBranch<Unit>(title, shown) { _, _ -> block() }
		run(title, command, changesFiles = true) { onProgress -> guarded(Unit, onProgress) }
	}

	private suspend fun storedCredentials(): GitCredentials? =
		withContext(Dispatchers.IO) {
			val username = credentials.getUsername()
			val token = credentials.getToken()
			if (username.isNullOrBlank() || token.isNullOrBlank()) null else GitCredentials(username, token)
		}

	fun cancelTask() = runner.cancel()

	fun clearConsole() = runner.clearConsole()

	/**
	 * Tells the user how an operation ended. If local changes were in the way of a checkout in [mode], [again]
	 * runs it in another one, in which only the changes that the user saw can be lost.
	 */
	private fun GitRepository.report(
		title: UiText,
		result: GitResult,
		done: UiText,
		mode: CheckoutMode = CheckoutMode.SAFE,
		again: ((CheckoutMode, lost: List<String>) -> Unit)? = null,
	) {
		when (result) {
			GitResult.Done -> {
				_events.trySend(GitEvent.Message(done))
			}

			GitResult.UpToDate -> {
				tell(R.string.git_already_up_to_date)
			}

			is GitResult.Conflicts -> {
				if (result.paths.isEmpty()) {
					open(GitDialog.Failure(title, UiText(R.string.git_error_nothing_left_of_commit)))
				} else {
					runner.print(result.paths.joinToString("\n") { "CONFLICT $it" }, ConsoleLine.Kind.ERROR)
					show(GitDialog.Conflicts)
				}
			}

			GitResult.StoppedForEdit -> {
				tell(R.string.git_rebase_stopped_to_edit)
			}

			is GitResult.LocalChanges -> {
				runner.print(result.paths.joinToString("\n"), ConsoleLine.Kind.ERROR)
				show(
					GitDialog.LocalChanges(
						paths = result.paths,
						// Files that are not tracked are in the way of a smart checkout too
						smart = again?.takeIf { mode == CheckoutMode.SAFE }?.let { { if (isOpen()) it(CheckoutMode.SMART, emptyList()) } },
						force = again?.let { { if (isOpen()) it(CheckoutMode.FORCE, result.paths) } },
					),
				)
			}

			is GitResult.StashNotRestored -> {
				open(GitDialog.Failure(title, UiText(R.string.git_error_stash_not_restored, result.message)))
			}

			is GitResult.Failed -> {
				open(GitDialog.Failure(title, UiText(R.string.git_text, result.reason)))
			}
		}
	}

	private fun confirm(
		title: UiText,
		message: UiText,
		confirm: UiText,
		action: () -> Unit,
	) {
		repository?.confirm(title, message, confirm, action)
	}

	/** Asks before doing something in this repository, and does not do it in another one. */
	private fun GitRepository.confirm(
		title: UiText,
		message: UiText,
		confirm: UiText,
		action: () -> Unit,
	) = show(GitDialog.Confirm(title, message, confirm, { if (isOpen()) action() }))

	/** [paths] for the console, where a few of them are enough. */
	private fun names(paths: List<String>): String = paths.joinToString(" ", limit = 5)

	// Repository

	fun initRepository() {
		val dir = projectDir() ?: return
		val title = UiText(R.string.initialize_git_repository)
		runner.launch(title, "git init") {
			try {
				GitRepositoryManager.initRepository(dir).close()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				fail(title, e)
			}
			refresh()
		}
	}

	/** Reads the setting again, as git can change it too, but never over a choice that is not written yet. */
	private suspend fun refreshWatermark(repo: GitRepository) {
		val choice = watermarkChoice
		if (watermarkDone != choice) return
		val saved =
			try {
				repo.isCommitWatermarkEnabled()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				log.warn("Failed to read again whether commits get a watermark", e)
				return
			}
		if (watermarkChoice == choice) _watermark.value = saved
	}

	fun setWatermark(enabled: Boolean) {
		val repo = repository ?: return
		_watermark.value = enabled
		val choice = ++watermarkChoice
		viewModelScope.launch {
			watermarkWrites.withLock {
				// It was changed again, which is written after this, or it is of another repository
				if (!repo.isOpen() || choice != watermarkChoice) return@launch
				try {
					repo.setCommitWatermarkEnabled(enabled)
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					log.warn("Failed to save whether commits mention the IDE", e)
					val saved = runCatching { repo.isCommitWatermarkEnabled() }.getOrDefault(true)
					if (!repo.isOpen()) return@launch
					if (choice == watermarkChoice) _watermark.value = saved
					tell(R.string.git_watermark_save_failed)
				} finally {
					watermarkDone = choice
				}
			}
		}
	}

	// Commit

	fun setMessage(message: String) = _draft.update { it.copy(message = message) }

	fun setSignOff(signOff: Boolean) = _draft.update { it.copy(signOff = signOff) }

	fun setChecked(
		paths: Collection<String>,
		checked: Boolean,
	) = _draft.update { it.copy(checked = if (checked) it.checked + paths else it.checked - paths.toSet()) }

	/** Takes only the files at [paths] into the next commit. */
	fun checkOnly(paths: Collection<String>) = _draft.update { it.copy(checked = paths.toSet()) }

	/** Amends the last commit instead of adding one. Its message is taken if the user has not typed one. */
	fun setAmend(amend: Boolean) {
		_draft.update { it.copy(amend = amend) }
		val repo = repository ?: return
		viewModelScope.launch {
			val last = query { history.commit("HEAD").message }.getOrNull() ?: return@launch
			// The draft is that of another one by now
			if (!repo.isOpen()) return@launch
			_draft.update {
				when {
					it.amend != amend -> it
					amend && it.message.isBlank() -> it.copy(message = last)
					!amend && it.message == last -> it.copy(message = "")
					else -> it
				}
			}
		}
	}

	/** Commits the checked files, and opens the push dialog after it if [push]. */
	fun commit(
		push: Boolean,
		watermarkText: String?,
	) {
		val draft = _draft.value
		val author = author()
		if (author == null) {
			repository?.run { show(GitDialog.Identity { if (isOpen()) commit(push, watermarkText) }) }
			return
		}
		val (status, required, shown) = _state.value.run { Triple(status, required, shown) }
		val files = (status.changes + status.untracked).filter { it.path in draft.checked || it.path in required }
		val message = withWatermark(draft.message, watermarkText.takeIf { _watermark.value })
		val title = UiText(R.string.git_task_commit)
		run(title, "git commit" + if (draft.amend) " --amend" else "", changesFiles = true) {
			val request =
				CommitRequest(
					message = message,
					paths = files.flatMap { listOfNotNull(it.path, it.oldPath) },
					amend = draft.amend,
					signOff = draft.signOff,
					author = author,
					allowUnsigned = integration.allowUnsigned,
					// An operation that was launched before can have checked out something else, or added the commit to amend
					expected = shown,
				)
			val commit =
				try {
					workTree.commit(request)
				} catch (_: GitException.HeadChanged) {
					open(GitDialog.Failure(title, UiText(R.string.git_error_head_moved)))
					return@run
				}
			runner.print("[${branches.current()?.name ?: "HEAD"} ${commit.shortHash}] ${commit.subject}")
			if (isOpen()) _draft.update { it.without(draft) }
			tell(R.string.git_committed, files.size, commit.subject)
			if (status.state == GitOperationState.CHERRY_PICKING || status.state == GitOperationState.REVERTING) {
				// The other commits that were chosen with this one
				val result = integration.continueOperation(author = author)
				if (result != GitResult.UpToDate) report(UiText(R.string.git_continue), result, UiText(R.string.git_operation_finished))
			}
			if (push) branches.current()?.let { show(GitDialog.Push(it.name)) }
		}
	}

	/** What is left of a draft after [committed] was. The user can have typed the next message meanwhile. */
	private fun CommitDraft.without(committed: CommitDraft) =
		copy(
			message = if (message == committed.message) "" else message,
			checked = checked - committed.checked,
			amend = amend && !committed.amend,
		)

	/** Asks, and then takes files back to the last commit. */
	fun rollback(changes: List<FileChange>) {
		if (changes.isEmpty()) return
		val title = UiText(R.string.git_rollback)
		confirm(title, UiText(R.string.git_rollback_message, changes.joinToString("\n") { it.path }), title) {
			run(title, "git restore " + names(changes.map { it.path }), changesFiles = true) {
				workTree.rollback(changes)
				tell(R.string.git_rolled_back, changes.size)
			}
		}
	}

	fun deleteFiles(changes: List<FileChange>) {
		if (changes.isEmpty()) return
		val title = UiText(R.string.git_delete)
		confirm(title, UiText(R.string.git_delete_message, changes.joinToString("\n") { it.path }), title) {
			run(title, "rm " + names(changes.map { it.path }), changesFiles = true) { workTree.delete(changes.map { it.path }) }
		}
	}

	fun addToGit(paths: List<String>) {
		run(UiText(R.string.git_add_to_git), "git add " + names(paths), readsFiles = true) { workTree.add(paths) }
	}

	fun ignore(paths: List<String>) {
		run(UiText(R.string.git_add_to_gitignore), "echo ${names(paths)} >> .gitignore", changesFiles = true) { workTree.ignore(paths) }
	}

	// Conflicts

	fun resolveWith(
		paths: List<String>,
		side: ConflictSide,
	) {
		val option = if (side == ConflictSide.OURS) "--ours" else "--theirs"
		run(UiText(R.string.git_conflicts), "git checkout $option " + names(paths), changesFiles = true) {
			workTree.resolveWith(paths, side)
		}
	}

	fun markResolved(paths: List<String>) {
		run(UiText(R.string.git_conflicts), "git add " + names(paths), changesFiles = true) { workTree.markResolved(paths) }
	}

	fun resolve(
		path: String,
		text: String,
	) {
		run(UiText(R.string.git_conflicts), "git add $path", changesFiles = true) { workTree.resolve(path, text) }
	}

	/**
	 * Writes what was chosen in a merge editor. It stays open if that fails, so that the choices are not lost. They
	 * are only dropped if the file was changed meanwhile, as they are not of what it has now.
	 */
	fun resolve(editor: GitDialog.MergeEditor) {
		val state = editor.state.value
		if (!state.isResolved) return
		run(UiText(R.string.git_conflicts), "git add ${editor.path}", changesFiles = true) {
			try {
				workTree.resolve(editor.path, state.resolve(), from = state.text)
				close(editor)
			} catch (e: GitException.FileChanged) {
				loadConflicts(editor)
				throw e
			}
		}
	}

	fun continueOperation() {
		val title = UiText(R.string.git_continue)
		run(title, "git ${commandOf(_state.value.status.state)} --continue", changesFiles = true) {
			report(title, integration.continueOperation(author = author()), UiText(R.string.git_operation_finished))
		}
	}

	/** @param stop The stop of the status that the user saw, as the rebase can be at another one by now. */
	fun skipCommit(stop: String) {
		val title = UiText(R.string.git_skip)
		run(title, "git rebase --skip", changesFiles = true) {
			report(title, integration.skip(stop), UiText(R.string.git_operation_finished))
		}
	}

	fun abortOperation() {
		val title = UiText(R.string.git_abort)
		confirm(title, UiText(R.string.git_abort_message), title) {
			run(title, "git ${commandOf(_state.value.status.state)} --abort", changesFiles = true) {
				report(title, integration.abort(), UiText(R.string.git_operation_aborted))
			}
		}
	}

	private fun commandOf(state: GitOperationState): String =
		when (state) {
			GitOperationState.REBASING -> "rebase"
			GitOperationState.CHERRY_PICKING -> "cherry-pick"
			GitOperationState.REVERTING -> "revert"
			GitOperationState.MERGING, GitOperationState.NONE -> "merge"
		}

	// Branches and tags

	fun checkout(
		name: String,
		mode: CheckoutMode = CheckoutMode.SAFE,
		lost: List<String> = emptyList(),
	) {
		val title = UiText(R.string.git_checkout)
		val force = if (mode == CheckoutMode.FORCE) "--force " else ""
		run(title, "git checkout $force$name", changesFiles = true) {
			val result = branches.checkout(name, mode, lost)
			val label = branches.current()?.name ?: name.removePrefix(Constants.R_TAGS)
			report(title, result, UiText(R.string.git_checked_out, label), mode) { otherMode, paths -> checkout(name, otherMode, paths) }
		}
	}

	fun createBranch(
		name: String,
		startPoint: String?,
		checkout: Boolean,
		mode: CheckoutMode = CheckoutMode.SAFE,
		lost: List<String> = emptyList(),
	) {
		val title = UiText(R.string.git_new_branch)
		val command = if (checkout) "git checkout -b $name" else "git branch $name"
		run(title, listOfNotNull(command, startPoint).joinToString(" "), changesFiles = checkout) {
			val result = branches.create(name, startPoint, checkout, mode, lost)
			report(title, result, UiText(R.string.git_branch_created, name), mode) { otherMode, paths ->
				createBranch(name, startPoint, checkout = true, otherMode, paths)
			}
		}
	}

	fun renameBranch(
		oldName: String,
		newName: String,
	) {
		run(UiText(R.string.git_rename), "git branch -m $oldName $newName") {
			branches.rename(oldName, newName)
			tell(R.string.git_branch_renamed, oldName, newName)
		}
	}

	/** Deletes a branch, after asking if it is one of a remote or has commits that are nowhere else. */
	fun deleteBranch(branch: GitBranch) {
		val title = UiText(R.string.git_delete)
		if (branch.isRemote) {
			val remote = branch.remoteName ?: return
			confirm(title, UiText(R.string.git_delete_remote_branch_message, branch.localName, remote), title) {
				runOnline(title, "git push $remote --delete ${branch.localName}") { credentials, onProgress ->
					reportPush(title, remotes.deleteBranch(remote, branch.localName, credentials, onProgress), UiText(R.string.git_branch_deleted, branch.name))
				}
			}
			return
		}
		val repo = repository ?: return
		viewModelScope.launch {
			val isMerged = query { branches.isMerged(branch.name) }.getOrDefault(false)
			val message = if (isMerged) R.string.git_delete_branch_message else R.string.git_delete_unmerged_branch_message
			repo.confirm(title, UiText(message, branch.name), title) {
				run(title, "git branch -D ${branch.name}") {
					branches.delete(branch.name)
					tell(R.string.git_branch_deleted, branch.name)
				}
			}
		}
	}

	fun setUpstream(
		branch: String,
		upstream: String?,
	) {
		val option = if (upstream == null) "--unset-upstream" else "--set-upstream-to=$upstream"
		run(UiText(R.string.git_tracked_branch), "git branch $option $branch") { branches.setUpstream(branch, upstream) }
	}

	fun createTag(
		name: String,
		revision: String,
		message: String,
	) {
		run(UiText(R.string.git_new_tag), "git tag $name ${revision.take(8)}") {
			branches.createTag(name, revision, message, author(), integration.allowUnsigned)
			tell(R.string.git_tag_created, name)
		}
	}

	fun deleteTag(name: String) {
		val title = UiText(R.string.git_delete)
		confirm(title, UiText(R.string.git_delete_tag_message, name), title) {
			run(title, "git tag -d $name") { branches.deleteTag(name) }
		}
	}

	fun pushTag(name: String) {
		val title = UiText(R.string.git_push_tag)
		runOnline(title, "git push origin $name") { credentials, onProgress ->
			val remote = remotes.defaultRemote(branches.current()?.name)
			reportPush(title, remotes.pushTag(remote, name, credentials, onProgress), UiText(R.string.git_pushed, name, remote))
		}
	}

	// Combining

	fun merge(
		source: String,
		options: MergeOptions = MergeOptions(),
	) {
		val title = UiText(R.string.git_merge)
		val flags =
			listOfNotNull(
				"--no-ff".takeIf { options.fastForward == MergeOptions.FastForward.NEVER },
				"--ff-only".takeIf { options.fastForward == MergeOptions.FastForward.ONLY },
				"--squash".takeIf { options.squash },
				"--no-commit".takeIf { !options.commit },
			)
		runOnBranch(title, (listOf("git merge") + flags + source).joinToString(" ")) {
			val into = branches.current()?.name ?: "HEAD"
			report(title, integration.merge(source, options), UiText(R.string.git_merge_success, source.removePrefix(Constants.R_TAGS), into))
		}
	}

	fun rebase(onto: String) {
		val title = UiText(R.string.git_rebase)
		runOnBranch(title, "git rebase $onto") {
			report(title, integration.rebase(onto), UiText(R.string.git_rebased, branches.current()?.name ?: "HEAD", onto.removePrefix(Constants.R_TAGS)))
		}
	}

	/** Checks a branch out, and puts its commits on top of the current one. */
	fun checkoutAndRebase(
		name: String,
		onto: String,
	) {
		val title = UiText(R.string.git_rebase)
		run(title, "git rebase $onto $name", changesFiles = true) {
			val checkedOut = branches.checkout(name)
			val result = if (checkedOut == GitResult.Done) integration.rebase(onto) else checkedOut
			report(title, result, UiText(R.string.git_rebased, name, onto))
		}
	}

	fun openRebaseEditor(commit: GitCommit) {
		val repo = repository ?: return
		viewModelScope.launch {
			query { GitDialog.RebaseEditor(target = integration.target(), steps = integration.rebaseSteps(commit.hash)) }
				.onSuccess { repo.show(it) }
				.onFailure { fail(UiText(R.string.git_interactive_rebase), it) }
		}
	}

	/** Does what was planned in an editor, which stays open if that is refused. */
	fun rebaseInteractively(editor: GitDialog.RebaseEditor) {
		val title = UiText(R.string.git_interactive_rebase)
		val steps = editor.plan.value.steps
		run(title, "git rebase -i", changesFiles = true) {
			val result = integration.rebaseInteractively(steps, editor.target)
			val outcome = if (result is GitResult.StashNotRestored) result.outcome else result
			if (outcome !is GitResult.LocalChanges) close(editor)
			report(title, result, UiText(R.string.git_history_changed))
		}
	}

	fun reword(
		dialog: GitDialog.Reword,
		message: String,
	) {
		val commit = dialog.commit
		val title = UiText(R.string.git_edit_commit_message)
		runOnBranch(title, "git rebase -i # reword ${commit.shortHash}", dialog.shown) {
			report(title, integration.reword(commit.hash, message, author()), UiText(R.string.git_history_changed))
		}
	}

	/** Opens the dialog to put the selected commits into one. */
	fun openSquash() {
		val commits =
			_log.value.selected
				.map { it.commit }
				.reversed()
		if (commits.size > 1) open(GitDialog.Squash(commits, _state.value.shown))
	}

	fun squash(
		dialog: GitDialog.Squash,
		message: String,
	) {
		val commits = dialog.commits
		val title = UiText(R.string.git_squash)
		runOnBranch(title, "git rebase -i # squash ${commits.joinToString(" ") { it.shortHash }}", dialog.shown) {
			report(title, integration.squash(commits.mapTo(LinkedHashSet()) { it.hash }, message), UiText(R.string.git_history_changed))
		}
	}

	/** Puts a commit into the one before it, and drops its message. */
	fun fixup(commit: GitCommit) {
		val parent = commit.parentHashes.singleOrNull() ?: return
		val title = UiText(R.string.git_fixup)
		runOnBranch(title, "git rebase -i # fixup ${commit.shortHash}") {
			val steps = integration.rebaseSteps(parent)
			// The log also shows other branches, and its parent can be on this one
			if (steps.none { it.commit.hash == commit.hash }) throw GitException.CannotEditHistory(commit.hash)
			val changed = steps.map { if (it.commit.hash == commit.hash) it.copy(action = RebaseAction.FIXUP) else it }
			report(title, integration.rebaseInteractively(changed), UiText(R.string.git_history_changed))
		}
	}

	fun dropCommits(commits: List<GitCommit>) {
		val title = UiText(R.string.git_drop_commit)
		val shown = _state.value.shown
		confirm(title, UiText(R.string.git_drop_commit_message, commits.joinToString("\n") { it.subject }), title) {
			runOnBranch(title, "git rebase -i # drop ${commits.joinToString(" ") { it.shortHash }}", shown) {
				report(title, integration.dropCommits(commits.mapTo(LinkedHashSet()) { it.hash }), UiText(R.string.git_history_changed))
			}
		}
	}

	/** Takes the last commit back, and leaves its changes to be committed again. */
	fun undoCommit(commit: GitCommit) {
		val parent = commit.parentHashes.firstOrNull()
		val title = UiText(R.string.git_undo_commit)
		if (parent == null) {
			open(GitDialog.Failure(title, UiText(R.string.git_error_cannot_edit_history, commit.shortHash)))
			return
		}
		val expected = GitHead(_state.value.branch?.fullName, commit.hash)
		run(title, "git reset --soft HEAD~1") {
			integration.reset(parent, ResetMode.SOFT, expected)
			if (isOpen()) _draft.update { if (it.message.isBlank()) it.copy(message = commit.message) else it }
			tell(R.string.git_commit_undone, commit.subject)
		}
	}

	fun cherryPick(commits: List<GitCommit>) {
		val title = UiText(R.string.git_cherry_pick)
		runOnBranch(title, "git cherry-pick ${commits.joinToString(" ") { it.shortHash }}") {
			report(title, integration.cherryPick(commits.map { it.hash }), UiText(R.string.git_cherry_picked, commits.size))
		}
	}

	fun revert(commits: List<GitCommit>) {
		val title = UiText(R.string.git_revert_commit)
		runOnBranch(title, "git revert ${commits.joinToString(" ") { it.shortHash }}") {
			report(title, integration.revert(commits.map { it.hash }), UiText(R.string.git_reverted, commits.size))
		}
	}

	/** Does what [dialog] showed, or nothing if something else is checked out by then. */
	fun reset(
		dialog: GitDialog.Reset,
		mode: ResetMode,
	) {
		val commit = dialog.commit
		run(UiText(R.string.git_reset), "git reset --${mode.name.lowercase()} ${commit.shortHash}", changesFiles = mode == ResetMode.HARD) {
			integration.reset(commit.hash, mode, GitHead(dialog.branch?.fullName, dialog.head))
			tell(R.string.git_reset_done, commit.shortHash)
		}
	}

	// Stashes

	fun stash(
		message: String,
		includeUntracked: Boolean,
	) {
		val command = listOfNotNull("git stash push", "-u".takeIf { includeUntracked }, message.takeIf { it.isNotBlank() }?.let { "-m \"$it\"" })
		run(UiText(R.string.git_stash_changes), command.joinToString(" "), changesFiles = true) {
			tell(if (stashes.create(message, includeUntracked)) R.string.git_stashed else R.string.no_uncommitted_changes)
		}
	}

	fun applyStash(
		stash: GitStash,
		drop: Boolean,
	) {
		val title = UiText(if (drop) R.string.git_stash_pop else R.string.git_stash_apply)
		run(title, "git stash ${if (drop) "pop" else "apply"} stash@{${stash.index}}", changesFiles = true) {
			val result = stashes.apply(stash, drop)
			// Some of it is in the files now, and the user is told that the rest is still in the stash
			if (result is GitResult.Conflicts || result is GitResult.StashNotRestored) stashes.forgetUnrestored(stash.hash)
			when (result) {
				GitResult.Done -> tell(R.string.git_stash_applied)
				is GitResult.Conflicts -> open(GitDialog.Failure(title, UiText(R.string.git_error_stash_conflicts)))
				is GitResult.StashNotRestored -> open(GitDialog.Failure(title, UiText(R.string.git_error_stash_staged, result.message)))
				else -> {
					val inTheWay = (result as? GitResult.LocalChanges)?.paths.orEmpty()
					val reason =
						if (inTheWay.isEmpty()) {
							UiText(R.string.git_error_stash_refused)
						} else {
							UiText(R.string.git_error_files_in_the_way, inTheWay.joinToString("\n"))
						}
					open(GitDialog.Failure(title, reason))
				}
			}
		}
	}

	/** Shows the files of [stash], or hides them if they are shown. */
	fun toggleStash(stash: GitStash) =
		_state.update { state ->
			state.copy(openStash = state.stashes.firstOrNull { it.key == stash.key && it.key != state.openStash?.key })
		}

	fun dropStash(stash: GitStash) {
		val title = UiText(R.string.git_stash_drop)
		confirm(title, UiText(R.string.git_stash_drop_message, stash.message), title) {
			run(title, "git stash drop stash@{${stash.index}}") { stashes.drop(stash) }
		}
	}

	fun clearStashes() {
		val title = UiText(R.string.git_stash_clear)
		confirm(title, UiText(R.string.git_stash_clear_message), title) {
			run(title, "git stash clear") { stashes.clear() }
		}
	}

	// Remotes

	fun fetch() {
		val title = UiText(R.string.git_fetch)
		runOnline(title, "git fetch --all --prune") { credentials, onProgress ->
			remotes.fetch(credentials = credentials, onProgress = onProgress)
			tell(R.string.git_fetched)
		}
	}

	/** Gets what is new on the branch that the current one tracks, or asks for one if it tracks none. */
	fun update() {
		val upstream = _state.value.branch?.upstream
		val branch = _state.value.branches.firstOrNull { it.isRemote && it.name == upstream }
		if (branch?.remoteName == null) {
			open(GitDialog.Pull)
		} else {
			pull(PullRequest(branch.remoteName!!, branch.localName))
		}
	}

	fun pull(request: PullRequest) {
		val title = UiText(R.string.git_pull)
		val option = if (request.rebase) "--rebase " else ""
		val pull =
			onShownBranch<GitCredentials?>(title) { credentials, onProgress ->
				val result = remotes.pull(request, credentials, onProgress)
				report(title, result, UiText(R.string.git_updated, branches.current()?.name.orEmpty()))
			}
		runOnline(title, "git pull $option${request.remote} ${request.remoteBranch}", changesFiles = true, block = pull)
	}

	fun push(request: PushRequest) {
		val title = UiText(R.string.git_push)
		val flags = listOfNotNull("--force-with-lease".takeIf { request.forceWithLease }, "--tags".takeIf { request.tags })
		val source = request.upTo?.take(8) ?: request.branch
		runOnline(
			title,
			(listOf("git push") + flags + request.remote + "$source:${request.remoteBranch}").joinToString(" "),
		) { credentials, onProgress ->
			val outcome = remotes.push(request, credentials, onProgress)
			val done = UiText(R.string.git_pushed, request.branch, "${request.remote}/${request.remoteBranch}")
			reportPush(title, outcome, done, request)
		}
	}

	/** Reads what a push would send. */
	suspend fun previewPush(
		source: String,
		remote: String,
		remoteBranch: String,
	): Result<PushPreview> =
		query {
			val tip = history.commit(source).hash
			val remoteTip = remotes.lastFetched(remote, remoteBranch)
			PushPreview(remote, remoteBranch, history.commitsBetween(remoteTip, tip), tip, remoteTip, history.countBetween(remoteTip, tip))
		}

	/** The next commits of [preview], after the first [skip]. */
	suspend fun olderToPush(
		preview: PushPreview,
		skip: Int,
	): Result<List<GitCommit>> = query { history.commitsBetween(preview.remoteTip, preview.tip, skip = skip) }

	/** Gets the commits that a push was refused for, and shows what there is to push then. */
	fun updateAndPush(
		request: PushRequest,
		rebase: Boolean,
	) {
		val title = UiText(R.string.git_pull)
		val option = if (rebase) "--rebase " else ""
		runOnline(title, "git pull $option${request.remote} ${request.remoteBranch}", changesFiles = true) { credentials, onProgress ->
			// A pull changes the branch that is checked out
			if (branches.current()?.name != request.branch) {
				open(GitDialog.Failure(title, UiText(R.string.git_error_other_branch, request.branch)))
				return@runOnline
			}
			val result = remotes.pull(PullRequest(request.remote, request.remoteBranch, rebase), credentials, onProgress)
			report(title, result, UiText(R.string.git_updated, request.branch))
			if (result != GitResult.Done && result != GitResult.UpToDate) return@runOnline
			show(GitDialog.Push(request.branch, remote = request.remote, remoteBranch = request.remoteBranch))
		}
	}

	private fun GitRepository.reportPush(
		title: UiText,
		outcome: PushOutcome,
		done: UiText,
		request: PushRequest? = null,
	) {
		when (outcome) {
			PushOutcome.Pushed -> {
				_events.trySend(GitEvent.Message(done))
			}

			PushOutcome.UpToDate -> {
				tell(R.string.git_already_up_to_date)
			}

			PushOutcome.RemoteHasMore -> {
				runner.print("rejected (non-fast-forward)", ConsoleLine.Kind.ERROR)
				if (request == null) {
					open(GitDialog.Failure(title, UiText(R.string.git_push_rejected_message)))
				} else {
					show(GitDialog.RemoteHasMore(request))
				}
			}

			is PushOutcome.Rejected -> {
				if (outcome.pushed.isNotEmpty()) runner.print("pushed: ${outcome.pushed.joinToString()}")
				runner.print(outcome.reason, ConsoleLine.Kind.ERROR)
				open(GitDialog.Failure(title, UiText(R.string.git_text, outcome.reason)))
			}

			is PushOutcome.Incomplete -> {
				runner.print("pushed: ${outcome.pushed.joinToString()}")
				runner.print("${outcome.place}: ${reasonOf(outcome.cause)}", ConsoleLine.Kind.ERROR)
				// After a sign-in it is all pushed again. The console still has what was pushed if the user does not sign in
				if (outcome.cause is GitException.AuthenticationRequired) throw outcome.cause
				open(GitDialog.Failure(title, UiText(R.string.git_error_push_incomplete, outcome.pushed.joinToString("\n"), outcome.place, reasonOf(outcome.cause))))
			}
		}
	}

	fun saveRemote(
		oldName: String?,
		name: String,
		url: String,
	) {
		// A URL can have a password in it
		val shown = url.replace(Regex("://[^/@]+@"), "://")
		val command = if (oldName == null) "git remote add $name $shown" else "git remote set-url $name $shown"
		run(UiText(R.string.git_remotes), command) {
			if (oldName == null) remotes.add(name, url) else remotes.setUrl(name, url)
		}
	}

	fun removeRemote(name: String) {
		val title = UiText(R.string.git_remove)
		confirm(title, UiText(R.string.git_remove_remote_message, name), title) {
			run(title, "git remote remove $name") { remotes.remove(name) }
		}
	}

	// Patches

	/** Makes a patch of a commit, or of files that are not committed, and offers to share it. */
	fun createPatch(
		name: String,
		from: GitVersion,
		to: GitVersion,
		paths: List<String> = emptyList(),
	) {
		run(UiText(R.string.git_create_patch), "git diff > $name.patch", readsFiles = GitVersion.WorkTree in listOf(from, to)) {
			val patch = GitEvent.SharePatch("$name.patch", history.patch(from, to, paths))
			// It waits for a screen that takes it, and the next operations do not
			viewModelScope.launch { _events.send(patch) }
		}
	}

	fun createCommitPatch(commit: GitCommit) {
		val repo = repository ?: return
		viewModelScope.launch {
			val parent = query { history.parentOf(commit.hash) }.getOrNull() ?: return@launch
			if (repo.isOpen()) createPatch(commit.shortHash, parent, GitVersion.Commit(commit.hash))
		}
	}

	/** Gives a file on disk the content that it has in a commit. */
	fun restoreVersion(
		path: String,
		commit: GitCommit,
	) {
		val title = UiText(R.string.git_get_version)
		confirm(title, UiText(R.string.git_get_version_message, path, commit.shortHash), title) {
			run(title, "git restore --source=${commit.shortHash} $path", changesFiles = true) {
				workTree.restoreVersion(path, commit.hash)
			}
		}
	}

	fun applyPatch(patch: String) {
		run(UiText(R.string.git_apply_patch), "git apply", changesFiles = true) {
			workTree.applyPatch(patch.toByteArray())
			tell(R.string.git_patch_applied)
		}
	}

	// Changes of the project

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onDocumentSaved(event: DocumentSaveEvent) = refresh()

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onProjectFilesChanged(event: ListProjectFilesRequestEvent) = refresh()

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onFileCreated(event: FileCreationEvent) = refresh()

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onFileDeleted(event: FileDeletionEvent) = refresh()

	@Subscribe(threadMode = ThreadMode.MAIN)
	fun onFileRenamed(event: FileRenameEvent) {
		val repo = repository ?: return
		runner.afterAll {
			repo.renamePath(event.file, event.newFile)
			refresh()
		}
	}
}
