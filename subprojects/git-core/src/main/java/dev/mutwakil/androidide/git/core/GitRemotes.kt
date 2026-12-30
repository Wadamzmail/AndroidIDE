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
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.PushResult
import org.eclipse.jgit.transport.RefLeaseSpec
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteConfig
import org.eclipse.jgit.transport.RemoteRefUpdate.Status
import org.eclipse.jgit.transport.TagOpt
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import kotlin.math.roundToInt

data class GitCredentials(
	val username: String,
	val token: String,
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
			git
				.remoteAdd()
				.setName(name)
				.setUri(URIish(url))
				.call()
		}
	}

	/** Gives a remote another URL. */
	suspend fun setUrl(
		name: String,
		url: String,
	) {
		io {
			val config = repository.config
			config.load()
			config.setString("remote", name, "url", URIish(url).toString())
			config.unset("remote", name, "pushurl")
			config.save()
		}
	}

	/** Removes a remote, its branches here, and the tracking of them. */
	suspend fun remove(name: String) {
		io {
			git.remoteRemove().setRemoteName(name).call()
			val config = repository.config
			config.load()
			for (branch in config.getSubsections("branch")) {
				if (config.getString("branch", branch, "remote") == name) {
					config.unset("branch", branch, "remote")
					config.unset("branch", branch, "merge")
				}
			}
			config.save()
			repository.refDatabase.getRefsByPrefix("${Constants.R_REMOTES}$name/").forEach { ref ->
				repository.updateRef(ref.name).apply { isForceUpdate = true }.delete()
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
		network(credentials) { provider, job ->
			val names = remote?.let(::listOf) ?: repository.remoteNames.toList()
			if (names.isEmpty()) throw GitException.NoRemote()
			names.forEach { requireSupported(it, isPush = false) }
			val host = if (remote == null) hostOf(defaultRemote(repository.branch)) else null
			for (name in names) {
				val isTrusted = remote != null || hostOf(name) == host
				try {
					git
						.fetch()
						.setRemote(name)
						.setRemoveDeletedRefs(true)
						.setTagOpt(TagOpt.AUTO_FOLLOW)
						.setTimeout(TIMEOUT_SECONDS)
						.setCredentialsProvider(provider.takeIf { isTrusted })
						.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
						.call()
				} catch (e: TransportException) {
					if (!isTrusted && isAuthError(e)) throw GitException.OtherHost(name)
					throw e
				}
			}
		}
	}

	/** Where a remote is, as far as credentials are concerned. */
	private fun hostOf(remote: String): Triple<String?, String?, Int>? =
		RemoteConfig(repository.config, remote).urIs.firstOrNull()?.let { Triple(it.scheme, it.host, it.port) }

	/** Gets the commits of a remote branch and merges them, or rebases the current branch on them. */
	suspend fun pull(
		request: PullRequest,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): GitResult =
		network(credentials) { provider, job ->
			if (repository.fullBranch?.startsWith(Constants.R_HEADS) != true) throw GitException.DetachedHead()
			requireSupported(request.remote, isPush = false)
			integration.checkCanBegin()

			suspend fun run(): GitResult {
				val result =
					git
						.pull()
						.setRemote(request.remote)
						.setRemoteBranchName(request.remoteBranch)
						.setRebase(request.rebase)
						.setFastForward(
							when (request.fastForward) {
								MergeOptions.FastForward.ALLOWED -> FastForwardMode.FF
								MergeOptions.FastForward.ONLY -> FastForwardMode.FF_ONLY
								MergeOptions.FastForward.NEVER -> FastForwardMode.NO_FF
							},
						).setTimeout(TIMEOUT_SECONDS)
						.setCredentialsProvider(provider)
						.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
						.call()
				return result.rebaseResult?.let(integration::resultOf)
					?: result.mergeResult?.let(integration::resultOf)
					?: GitResult.UpToDate
			}

			try {
				if (request.rebase) stashes.around(::run) else run()
			} catch (e: CheckoutConflictException) {
				GitResult.LocalChanges(e.conflictingPaths.orEmpty())
			}
		}

	/** Sends commits. A branch that tracks nothing tracks the one that it was pushed to from then on. */
	suspend fun push(
		request: PushRequest,
		credentials: GitCredentials? = null,
		onProgress: (GitProgress) -> Unit = {},
	): PushOutcome =
		network(credentials) { provider, job ->
			requireSupported(request.remote, isPush = true)
			val destination = Constants.R_HEADS + request.remoteBranch
			val source = request.upTo?.let { resolveCommit(it).name } ?: (Constants.R_HEADS + request.branch)
			val command =
				git
					.push()
					.setRemote(request.remote)
					.setRefSpecs(RefSpec("$source:$destination").setForceUpdate(request.forceWithLease))
					.setTimeout(TIMEOUT_SECONDS)
					.setCredentialsProvider(provider)
					.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
			if (request.forceWithLease) {
				// Refused if the remote has commits that were never fetched
				val known = repository.resolve("${Constants.R_REMOTES}${request.remote}/${request.remoteBranch}")
				// The zero id is for a branch that must not exist. Without any, JGit checks nothing
				command.setRefLeaseSpecs(RefLeaseSpec(destination, (known ?: ObjectId.zeroId()).name))
			}
			if (request.tags) command.setPushTags()

			val results = command.call().toList()
			// Also if only a tag was refused
			if (results.flatMap { it.remoteUpdates }.any { it.remoteName == destination && it.status in ACCEPTED }) {
				if (BranchConfig(repository.config, request.branch).trackingBranch == null) {
					repository.config.track(request.branch, request.remote, request.remoteBranch)
					repository.config.save()
				}
			}
			outcomeOf(results)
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
		network(credentials) { provider, job ->
			requireSupported(remote, isPush = true)
			outcomeOf(
				git
					.push()
					.setRemote(remote)
					.setRefSpecs(RefSpec(spec))
					.setTimeout(TIMEOUT_SECONDS)
					.setCredentialsProvider(provider)
					.setProgressMonitor(CoroutineProgressMonitor(job, onProgress))
					.call(),
			)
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
		val config = RemoteConfig(repository.config, remote)
		val urls = if (isPush) config.pushURIs.ifEmpty { config.urIs } else config.urIs
		val ssh = urls.firstOrNull { it.host != null && it.scheme in SSH_SCHEMES }
		if (ssh != null) throw GitException.SshNotSupported(ssh.toString())
	}

	private suspend fun <T> network(
		credentials: GitCredentials?,
		block: suspend (CredentialsProvider?, Job) -> T,
	): T =
		io {
			val job = coroutineContext.job
			try {
				block(credentials?.let { UsernamePasswordCredentialsProvider(it.username, it.token) }, job)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				// JGit throws whatever it was doing when the monitor told it to stop
				ensureActive()
				if (e is TransportException && isAuthError(e)) throw GitException.AuthenticationRequired(rejected = credentials != null)
				throw e
			}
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
