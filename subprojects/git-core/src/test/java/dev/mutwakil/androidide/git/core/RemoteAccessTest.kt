package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.models.PullRequest
import dev.mutwakil.androidide.git.core.models.PushRequest
import kotlinx.coroutines.test.runTest
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.URIish
import org.junit.After
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class RemoteAccessTest {
	@get:Rule
	val git = GitTestRepository()

	private val credentials = GitCredentials("user", "token")
	private val expected = "Basic " + Base64.getEncoder().encodeToString("user:token".toByteArray())
	private val servers = mutableListOf<Server>()

	/** Answers each request with what [answer] makes of its `Authorization`. */
	private inner class Server(
		address: InetAddress = InetAddress.getByName("127.0.0.1"),
		private val answer: (path: String, authorization: String?) -> String,
	) {
		private val socket = ServerSocket(0, 50, address)
		val url = "http://${address.hostAddress}:${socket.localPort}"

		/** What the requests had for `Authorization`. */
		val received = CopyOnWriteArrayList<String?>()

		init {
			servers += this
			thread(isDaemon = true) {
				while (!socket.isClosed) {
					val client = runCatching { socket.accept() }.getOrNull() ?: break
					client.use {
						val lines = generateSequence(client.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
						if (lines.isEmpty()) return@use
						val authorization = lines.firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }?.substringAfter(":")?.trim()
						received += authorization
						val response = answer(lines[0].split(" ")[1], authorization)
						client.getOutputStream().write("HTTP/1.1 $response\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
					}
				}
			}
		}

		fun close() = socket.close()
	}

	@After
	fun closeServers() = servers.forEach { it.close() }

	private val signIn = "401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"git\""

	private suspend fun errorOf(
		url: String,
		action: suspend GitRemotes.() -> Unit,
	): Throwable? {
		if (git.repo.remotes.list().isEmpty()) git.repo.remotes.add("origin", "$url/a.git") else git.repo.remotes.setUrl("origin", "$url/a.git")
		return runCatching { git.repo.remotes.action() }.exceptionOrNull()
	}

	@Test
	fun `credentials do not follow a redirect to another server`() =
		runTest {
			git.commit("first", "a" to "1")
			val other = Server { _, _ -> signIn }
			val always = Server { path, _ -> "302 Found\r\nLocation: ${other.url}$path" }
			val afterSignIn = Server { path, authorization -> if (authorization == null) signIn else "302 Found\r\nLocation: ${other.url}$path" }

			for (server in listOf(always, afterSignIn)) {
				other.received.clear()
				assertThat(errorOf(server.url) { fetch("origin", credentials) }).isInstanceOf(GitException.OtherHost::class.java)
				assertThat(errorOf(server.url) { push(PushRequest("origin", "main"), credentials) }).isInstanceOf(GitException.OtherHost::class.java)
				assertThat(other.received).isNotEmpty()
				assertThat(other.received.filterNotNull()).isEmpty()
			}
			assertThat(afterSignIn.received).contains(expected)
		}

	@Test
	fun `credentials follow a redirect on the same server`() =
		runTest {
			lateinit var server: Server
			server =
				Server { path, authorization ->
					when {
						path.startsWith("/a.git") -> "302 Found\r\nLocation: ${server.url}/b.git${path.removePrefix("/a.git")}"
						authorization == null -> signIn
						else -> "404 Not Found"
					}
				}

			val failure = errorOf(server.url) { fetch("origin", credentials) }

			assertThat(failure).isNotInstanceOf(GitException::class.java)
			assertThat(server.received).contains(expected)
		}

	@Test
	fun `a token that the server refuses is asked for again`() =
		runTest {
			val server = Server { _, _ -> signIn }
			assertThat((errorOf(server.url) { fetch("origin", credentials) } as GitException.AuthenticationRequired).rejected).isTrue()
			assertThat((errorOf(server.url) { fetch("origin") } as GitException.AuthenticationRequired).rejected).isFalse()
		}

	@Test
	fun `credentials are not sent without encryption`() =
		runTest {
			val address =
				NetworkInterface
					.getNetworkInterfaces()
					.asSequence()
					.flatMap { it.inetAddresses.asSequence() }
					.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
			assumeNotNull(address)
			val server = Server(address!!) { _, _ -> signIn }

			for (given in listOf(credentials, null)) {
				assertThat(errorOf(server.url) { fetch("origin", given) }).isInstanceOf(GitException.NotEncrypted::class.java)
			}
			// Nor those in the URL
			Git.open(git.dir).use {
				// Not with setUrl, which leaves the password out
				it.repository.config.setString("remote", "origin", "url", server.url.replace("//", "//user:token@") + "/a.git")
				it.repository.config.save()
			}
			assertThat(git.file(".git/config").readText()).contains("user:token@")
			assertThat(runCatching { git.repo.remotes.fetch("origin") }.exceptionOrNull()).isInstanceOf(GitException.NotEncrypted::class.java)
			// A token alone is in place of the user
			git.file(".git/config").writeText(git.file(".git/config").readText().replace("user:token@", "token@"))
			for (given in listOf(credentials, null)) {
				val failure = runCatching { git.repo.remotes.fetch("origin", given) }.exceptionOrNull()
				assertThat(failure).isInstanceOf(GitException.NotEncrypted::class.java)
				assertThat((failure as GitException.NotEncrypted).toString()).doesNotContain("token")
			}
			assertThat(server.received).isNotEmpty()
			assertThat(server.received.filterNotNull()).isEmpty()
		}

	@Test
	fun `a token in place of the user is in no cause either`() =
		runTest {
			git.commit("first", "a" to "1")
			git.write("a", "local")
			val server =
				Server { _, _ ->
					// The stashed changes of a pull cannot come back over this
					git.write("a", "written at ${System.nanoTime()}")
					"404 Not Found"
				}
			git.file(".git/config").appendText("[remote \"origin\"]\n\turl = ${server.url.replace("//", "//secret@")}/a.git\n\tfetch = +refs/heads/*:refs/remotes/origin/*\n")

			fun messagesOf(e: Throwable): List<String> = listOf(e.message.orEmpty()) + listOfNotNull(e.cause).flatMap(::messagesOf) + e.suppressed.flatMap(::messagesOf)
			val remotes = git.repo.remotes
			val accesses =
				listOf<suspend () -> Any?>(
					{ remotes.fetch("origin") },
					{ remotes.push(PushRequest("origin", "main")) },
					{ remotes.pull(PullRequest("origin", "main", rebase = true)) },
				)
			val failures = accesses.map { access -> runCatching { access() }.exceptionOrNull()!! }
			for (failure in failures) {
				assertThat(messagesOf(failure).filter { "/a.git" in it }).isNotEmpty()
				assertThat(messagesOf(failure).filter { "secret" in it }).isEmpty()
			}
			assertThat(failures.last()).isInstanceOf(GitException.StashLeft::class.java)
		}

	@Test
	fun `only https and this device are private`() {
		fun origin(url: String) = Origin.of(URIish(url))!!
		for (url in listOf("https://example.com/a", "http://localhost:80/a", "http://127.0.0.1/a")) assertThat(origin(url).isPrivate).isTrue()
		for (url in listOf("http://example.com/a", "http://localhost.example.com/a", "http://127.0.0.1.example.com/a", "http://10.0.0.1/a")) {
			assertThat(origin(url).isPrivate).isFalse()
		}
		assertThat(origin("https://Example.com/a")).isEqualTo(origin("https://example.com:443/b"))
		assertThat(origin("https://example.com/a")).isNotEqualTo(origin("http://example.com/a"))
	}

	@Test
	fun `what was pushed is told also if another place wants a sign-in`() =
		runTest {
			val server = Server { _, _ -> signIn }
			val bare = git.newDirectory("bare.git")
			Git
				.init()
				.setBare(true)
				.setDirectory(bare)
				.call()
				.close()
			git.commit("first", "a" to "1")
			git.repo.remotes.add("origin", bare.toURI().toString())
			val config = git.file(".git/config")
			val before = config.readText()

			fun places(vararg urls: String) = config.writeText(before + "[remote \"origin\"]\n" + urls.joinToString("") { "\tpushurl = $it\n" })

			suspend fun push(branch: String) = git.repo.remotes.push(PushRequest("origin", "main", remoteBranch = branch)) as PushOutcome.Incomplete

			places(server.url + "/a.git", bare.toURI().toString())
			val outcome = push("one")
			assertThat(outcome.pushed.single()).startsWith("one (file:")
			assertThat((outcome.cause as GitException.AuthenticationRequired).rejected).isFalse()

			// A sign-in is for the first place, and would not help
			places(bare.toURI().toString(), server.url + "/a.git")
			assertThat(push("two").cause).isInstanceOf(GitException.OtherHost::class.java)
			assertThat(runCatching { git.repo.remotes.push(PushRequest("origin", "main", remoteBranch = "two")) }.exceptionOrNull()).isInstanceOf(GitException.OtherHost::class.java)
		}

	@Test
	fun `credentials that one server asked for do not go to another one`() =
		runTest {
			val server = Server { _, _ -> signIn }
			val asked = errorOf(server.url) { fetch("origin") } as GitException.AuthenticationRequired
			assertThat(asked.server).isEqualTo(server.url)

			// The URL of the remote is another one by then
			val other = Server { _, _ -> signIn }
			val given = credentials.copy(server = asked.server)
			assertThat(errorOf(other.url) { fetch("origin", given) }).isInstanceOf(GitException.OtherHost::class.java)
			assertThat(other.received.filterNotNull()).isEmpty()

			errorOf(server.url) { fetch("origin", given) }
			assertThat(server.received).contains(expected)
		}
}
