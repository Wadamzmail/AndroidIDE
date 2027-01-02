package dev.mutwakil.androidide.git.core

import dev.mutwakil.androidide.git.core.models.GitProgress
import dev.mutwakil.androidide.git.core.models.GitRemote
import dev.mutwakil.androidide.git.core.models.GitResult
import dev.mutwakil.androidide.git.core.models.MergeOptions
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.PushRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import org.eclipse.jgit.api.MergeCommand.FastForwardMode
import org.eclipse.jgit.api.errors.CheckoutConflictException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.BranchConfig
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.PushResult
import org.eclipse.jgit.transport.RefLeaseSpec
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteConfig
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.RemoteRefUpdate.Status
import org.eclipse.jgit.transport.TagOpt
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.URIish
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

data class GitCredentials(
	val username: String,
	val token: String,
	/** The only server that they are for, as of [GitException.AuthenticationRequired], or null for that of the remote. */
	val server: String? = null,
) {
	override fun toString() = "GitCredentials($username)"
}

/** Remotes, and everything that needs the network. */
class GitRemotes internal constructor(
	repository: Repository,
	private val integration: GitIntegration,
	private val stashes: GitStashes,
) : GitComponent(repository) {
	companion object {
		private val ACCEPTED = setOf(Status.OK, Status.UP_TO_DATE, Status.NON_EXISTING)
		private const val TIMEOUT_SECONDS = 60

		/** A URL as `git@host:path` has no scheme. */
		private val SSH_SCHEMES = setOf(null, "ssh", "git+ssh", "ssh+git")
		private val USER_OF_URL = Regex("(?<=://)[^/@\\s]+@")
		private val AUTH_ERRORS = listOf("not authorized", "authentication is required", "no credentialsprovider", "not permitted")
	}

	suspend fun list(): List<GitRemote> =
		io {
			RemoteConfig
				.getAllRemoteConfigs(repository.config)
				.filter { it.urIs.isNotEmpty() }
				.map { config ->
					val url = config.urIs.first().toString()
					GitRemote(config.name, url, config.pushURIs.firstOrNull()?.toString() ?: url)
				}
		}

	suspend fun add(
		name: String,
		url: String,
	) {
		io {
			repository.withConfigRestored {
				git
					.remoteAdd()
					.setName(name)
					.setUri(URIish(url))
					.call()
			}
		}
	}

	/** Gives a remote another URL. */
	suspend fun setUrl(
		name: String,
		url: String,
	) {
		io {
			repository.changeConfig {
				setString("remote", name, "url", URIish(url).toString())
				unset("remote", name, "pushurl")
			}
		}
	}

	/** Removes a remote, its branches here, and the tracking of them. */
	suspend fun remove(name: String) {
		io {
			// First, so that it can be tried again if one of them is locked
			for (ref in repository.refDatabase.getRefsByPrefix("${Constants.R_REMOTES}$name/")) {
				// Without what it may point to
				val update = repository.updateRef(ref.name, true).apply { isForceUpdate = true }
				when (val result = update.delete()) {
					RefUpdate.Result.FORCED, RefUpdate.Result.NEW, RefUpdate.Result.NO_CHANGE, RefUpdate.Result.FAST_FORWARD -> Unit
					RefUpdate.Result.LOCK_FAILURE -> throw GitException.Locked(File(repository.directory, ref.name + Constants.LOCK_SUFFIX), IOException("${ref.name}: $result"))
					else -> throw IOException("${ref.name} could not be deleted: $result")
				}
			}
			repository.changeConfig {
				unsetSection("remote", name)
				for (branch in getSubsections("branch")) {
					if (getString("branch", branch, "remote") == name) {
						unset("branch", branch, "remote")
						unset("branch", branch, "merge")
					}
				}
			}
		}
	}

	/** The remote that a branch goes to: the one that it tracks, or else `origin`, or else the first. */
	suspend fun defaultRemote(branch: String?): String =
		io {
			val names = repository.remoteNames
			branch?.let { BranchConfig(repository.config, it).remote }?.takeIf { it in names }
				?: names.firstOrNull { it == Constants.DEFAULT_REMOTE_NAME }
				?: names.firstOrNull()
				?: throw GitException.NoRemote()
		}

	/**
	 * Gets the commits of a remote, or of all. Forgets the branches that are not there any more. If it is all, then
	 * [credentials] only go to those on the host of the [defaultRemote], and the others are asked without.
	 */
	suspend fun fetch(
		remote: String? = null,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	) {
		network { job ->
			val names = remote?.let(::listOf) ?: repository.remoteNames.toList()
			if (names.isEmpty()) throw GitException.NoRemote()
			names.forEach { requireSupported(it, isPush = false) }
			val main = if (remote == null) originOf(defaultRemote(repository.branch)) else null
			for (name in names) {
				val isTrusted = remote != null || originOf(name) == main
				try {
					access(name, isPush = false, credentials.takeIf { isTrusted }) {
						it
							.applyTo(git.fetch())
							.setRemote(name)
							.setRemoveDeletedRefs(true)
							.setTagOpt(TagOpt.AUTO_FOLLOW)
							.setTimeout(TIMEOUT_SECONDS)
							.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
							.call()
					}
				} catch (e: GitException.AuthenticationRequired) {
					throw if (isTrusted) e else GitException.OtherHost(name)
				}
			}
		}
	}

	/** Where a remote is, as far as credentials are concerned. */
	private fun originOf(remote: String): Origin? = urlsOf(remote, isPush = false).firstOrNull()?.let(Origin::of)

	private fun urlsOf(
		remote: String,
		isPush: Boolean,
	): List<URIish> {
		val config = RemoteConfig(repository.config, remote)
		return if (isPush) config.pushURIs.ifEmpty { config.urIs } else config.urIs
	}

	/** Runs [block] with the access to [remote], and tells why a sign-in would not help if it is so. */
	private fun <T> access(
		remote: String,
		isPush: Boolean,
		credentials: GitCredentials?,
		block: (RemoteAccess) -> T,
	): T {
		val access = RemoteAccess(remote, urlsOf(remote, isPush).firstOrNull(), credentials)
		try {
			return block(access)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			if (e is TransportException && isAuthError(e)) throw access.refusalOf() ?: GitException.AuthenticationRequired(rejected = credentials != null, access.server)
			// Here already, as a stash that stays puts this into an error of its own
			throw withoutUsers(e)
		}
	}

	/** Gets the commits of a remote branch and merges them, or rebases the current branch on them. */
	suspend fun pull(
		request: PullRequest,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): GitResult =
		network { job ->
			requireSupported(request.remote, isPush = false)

			fun check() {
				if (repository.fullBranch?.startsWith(Constants.R_HEADS) != true) throw GitException.DetachedHead()
				integration.checkCanBegin()
			}

			fun pullNow(access: RemoteAccess): GitResult {
				val result =
					access
						.applyTo(git.pull())
						.setRemote(request.remote)
						.setRemoteBranchName(request.remoteBranch)
						// Of the two, git lets --ff-only win. JGit would rebase then
						.setRebase(request.rebase && request.fastForward != MergeOptions.FastForward.ONLY)
						.setFastForward(
							when (request.fastForward) {
								MergeOptions.FastForward.ALLOWED -> FastForwardMode.FF
								MergeOptions.FastForward.ONLY -> FastForwardMode.FF_ONLY
								MergeOptions.FastForward.NEVER -> FastForwardMode.NO_FF
							},
						).setTimeout(TIMEOUT_SECONDS)
						.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
						.call()
				return result.rebaseResult?.let(integration::resultOf)
					?: result.mergeResult?.let(integration::resultOf)
					?: GitResult.UpToDate
			}

			// The branch that the commits are for stays checked out until they are merged
			suspend fun run(): GitResult {
				if (!request.rebase) check()
				return access(request.remote, isPush = false, credentials, ::pullNow)
			}

			try {
				if (request.rebase) {
					// Before the local changes are stashed
					check()
					stashes.around(::run)
				} else {
					stashes.alone(::run)
				}
			} catch (e: CheckoutConflictException) {
				GitResult.LocalChanges(e.conflictingPaths.orEmpty())
			}
		}

	/** The last commit of a remote branch as of the last fetch, or null if it is not known. */
	suspend fun lastFetched(
		remote: String,
		branch: String,
	): String? = io { tipOf(remote, branch) }

	private fun tipOf(
		remote: String,
		branch: String,
	): String? = repository.exactRef("${Constants.R_REMOTES}$remote/$branch")?.objectId?.name

	/** Sends commits. A branch that tracks nothing tracks the one that it was pushed to from then on. */
	suspend fun push(
		request: PushRequest,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): PushOutcome =
		network { job ->
			requireSupported(request.remote, isPush = true)
			val destination = Constants.R_HEADS + request.remoteBranch
			// An expression, as JGit takes a hash alone for a ref if one is called like it
			val source = request.upTo?.let { "${resolveCommit(it).name}^{commit}" } ?: (Constants.R_HEADS + request.branch)
			val specs = listOfNotNull(RefSpec("$source:$destination").setForceUpdate(request.forceWithLease), Transport.REFSPEC_TAGS.takeIf { request.tags })
			val leases = mutableListOf<RefLeaseSpec>()
			if (request.forceWithLease) {
				// Refused if the remote has commits that were never fetched
				// Without any, JGit checks nothing
				val known = request.lease ?: tipOf(request.remote, request.remoteBranch) ?: PushRequest.NO_COMMIT
				leases.add(RefLeaseSpec(destination, known))
			}
			send(job, request.remote, specs, leases, credentials, onProgress) { update ->
				// Also if only a tag was refused, or another place could not be reached
				if (update.remoteName == destination && BranchConfig(repository.config, request.branch).trackingBranch == null) {
					repository.changeConfig {
						// Another operation can have set one since
						if (BranchConfig(this, request.branch).trackingBranch == null) track(request.branch, request.remote, request.remoteBranch)
					}
				}
			}
		}

	/**
	 * Pushes to all places of a remote, as the command of JGit does. But that forgets what it did when one of the
	 * places fails.
	 *
	 * @param onAccepted Called for each ref that is at the remote now.
	 */
	private fun send(
		job: Job,
		remote: String,
		specs: List<RefSpec>,
		leases: List<RefLeaseSpec>,
		credentials: GitCredentials?,
		onProgress: (GitProgress) -> Unit,
		onAccepted: (RemoteRefUpdate) -> Unit = {},
	): PushOutcome {
		// A remote that is gone from the config has none, and nothing would be sent
		val urls = urlsOf(remote, isPush = true).ifEmpty { throw GitException.NoRemote() }
		val access = RemoteAccess(remote, urls.firstOrNull(), credentials)
		val results = mutableListOf<PushResult>()
		val failures = mutableListOf<Pair<URIish, Exception>>()
		for (url in urls) {
			try {
				Transport.open(repository, url, remote).use { transport ->
					transport.applyConfig(RemoteConfig(repository.config, remote))
					transport.timeout = TIMEOUT_SECONDS
					access.applyTo(transport)
					val updates = transport.findRemoteRefUpdatesFor(specs, leases.associateBy { it.ref })
					results += transport.push(CoroutineProgressMonitor(job, onProgress), updates)
				}
				results.last().remoteUpdates.filter { it.status in ACCEPTED }.forEach(onAccepted)
			} catch (e: Exception) {
				// Stopped by the user, or by what shows the progress
				if (e is CancellationException || !job.isActive) throw e
				failures += url to
					when {
						!isAuthError(e) -> withoutUsers(e).let { if (it is IOException) TransportException(it.message, it) else it }

						// A sign-in is only for the first one
						Origin.of(url) != Origin.of(urls.first()) -> GitException.OtherHost(remote)

						else -> access.refusalOf() ?: GitException.AuthenticationRequired(rejected = credentials != null, access.server)
					}
			}
		}
		val (url, failure) = failures.firstOrNull() ?: return outcomeOf(results)
		failures.drop(1).forEach { (_, other) -> if (other !== failure) failure.addSuppressed(other) }
		val pushed =
			results.flatMap { result ->
				result.remoteUpdates.filter { it.status == Status.OK }.map { "${Repository.shortenRefName(it.remoteName)} (${withoutUser(result.uri)})" }
			}
		if (pushed.isEmpty()) throw failure
		return PushOutcome.Incomplete(pushed, withoutUser(url), failure)
	}

	suspend fun pushTag(
		remote: String,
		tag: String,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): PushOutcome = pushRef(remote, "${Constants.R_TAGS}$tag:${Constants.R_TAGS}$tag", credentials, onProgress)

	/** Deletes a branch on a remote. [branch] is its name there. */
	suspend fun deleteBranch(
		remote: String,
		branch: String,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): PushOutcome = pushRef(remote, ":${Constants.R_HEADS}$branch", credentials, onProgress)

	private suspend fun pushRef(
		remote: String,
		spec: String,
		credentials: GitCredentials?,
		onProgress: (GitProgress) -> Unit,
	): PushOutcome =
		network { job ->
			requireSupported(remote, isPush = true)
			send(job, remote, listOf(RefSpec(spec)), emptyList(), credentials, onProgress)
		}

	private fun outcomeOf(results: Iterable<PushResult>): PushOutcome {
		val updates = results.flatMap { it.remoteUpdates }
		val failed = updates.firstOrNull { it.status !in ACCEPTED }
		val pushed = updates.filter { it.status == Status.OK }.map { Repository.shortenRefName(it.remoteName) }
		return when {
			failed == null -> if (updates.any { it.status == Status.OK }) PushOutcome.Pushed else PushOutcome.UpToDate
			pushed.isNotEmpty() -> PushOutcome.Rejected("${Repository.shortenRefName(failed.remoteName)}: ${failed.message ?: failed.status.name}", pushed)
			failed.status == Status.REJECTED_NONFASTFORWARD -> PushOutcome.RemoteHasMore
			failed.status == Status.REJECTED_REMOTE_CHANGED -> PushOutcome.RemoteHasMore
			else -> PushOutcome.Rejected(failed.message ?: failed.status.name, pushed)
		}
	}

	/** Refuses remotes over SSH. JGit has no transport for it here, and only says that the remote hung up. */
	private fun requireSupported(
		remote: String,
		isPush: Boolean,
	) {
		// A fetch only uses the first one, and a push all
		val ssh = urlsOf(remote, isPush).take(if (isPush) Int.MAX_VALUE else 1).firstOrNull { it.host != null && it.scheme in SSH_SCHEMES }
		if (ssh != null) throw GitException.SshNotSupported(ssh.toString())
	}

	private suspend fun <T> network(block: suspend (Job) -> T): T =
		io {
			val job = coroutineContext.job
			try {
				block(job)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				// JGit throws whatever it was doing when the monitor told it to stop
				ensureActive()
				throw withoutUsers(e)
			}
		}

	/**
	 * The messages of JGit have the URL without the password, but a token can be in place of the user. They are also in
	 * the causes, which a log shows. Errors of this library have none, and only causes that were here before.
	 */
	private fun withoutUsers(e: Exception): Exception {
		fun hasUser(error: Throwable): Boolean =
			USER_OF_URL.containsMatchIn(error.message.orEmpty()) || error.cause?.let(::hasUser) == true || error.suppressed.any(::hasUser)

		fun copyOf(error: Throwable): TransportException {
			val message = (error.message ?: error.toString()).replace(USER_OF_URL, "")
			val copy = error.cause?.let { TransportException(message, copyOf(it)) } ?: TransportException(message)
			copy.stackTrace = error.stackTrace
			error.suppressed.forEach { copy.addSuppressed(copyOf(it)) }
			return copy
		}
		return if (e is GitException || !hasUser(e)) e else copyOf(e)
	}

	private fun isAuthError(e: Throwable): Boolean =
		generateSequence(e) { it.cause }.take(5).any { cause ->
			val message = cause.message.orEmpty()
			AUTH_ERRORS.any { message.contains(it, ignoreCase = true) }
		}
}

/** What a remote did with what was pushed. */
sealed interface PushOutcome {
	data object Pushed : PushOutcome

	data object UpToDate : PushOutcome

	/** Refused, as the remote has commits that the pushed ones do not include. */
	data object RemoteHasMore : PushOutcome

	/** Refused, except for the branches and tags in [pushed]. */
	data class Rejected(
		val reason: String,
		val pushed: List<String> = emptyList(),
	) : PushOutcome

	/**
	 * The remote has several places, and [pushed] arrived at one of them, but [place] failed with [cause]. That can
	 * be [GitException.AuthenticationRequired], and then all can be pushed again after a sign-in.
	 */
	data class Incomplete(
		val pushed: List<String>,
		val place: String,
		val cause: Exception,
	) : PushOutcome
}

/** Tells the progress of JGit, and stops it when [job] is cancelled. */
internal class CoroutineProgressMonitor(
	private val job: Job,
	private val onProgress: (GitProgress) -> Unit,
) : ProgressMonitor {
	private var title = ""
	private var total = ProgressMonitor.UNKNOWN
	private var done = 0
	private var lastPercent = -1

	override fun start(totalTasks: Int) = Unit

	override fun beginTask(
		title: String?,
		totalWork: Int,
	) {
		this.title = title.orEmpty()
		total = totalWork
		done = 0
		lastPercent = -1
		onProgress(GitProgress(this.title, null))
	}

	override fun update(completed: Int) {
		done += completed
		if (total <= 0) return
		val percent = (done * 100f / total).roundToInt().coerceIn(0, 100)
		if (percent == lastPercent) return
		lastPercent = percent
		onProgress(GitProgress(title, percent / 100f))
	}

	override fun endTask() = Unit

	override fun isCancelled(): Boolean = !job.isActive

	override fun showDuration(enabled: Boolean) = Unit
}
