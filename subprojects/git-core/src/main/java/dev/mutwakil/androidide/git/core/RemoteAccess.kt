package dev.mutwakil.androidide.git.core

import org.eclipse.jgit.api.TransportCommand
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.HttpTransport
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.TransportHttp
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.transport.http.HttpConnection
import org.eclipse.jgit.transport.http.HttpConnectionFactory
import org.eclipse.jgit.transport.http.HttpConnectionFactory2
import java.net.InetAddress
import java.net.Proxy
import java.net.URL

/** A URL to show. A token can be in place of the user. */
internal fun withoutUser(url: URIish): String = url.setUser(null).setPass(null).toString()

/** Where a user name and a token can go. */
internal data class Origin(
	val scheme: String,
	val host: String,
	val port: Int,
) {
	/** Whether nobody on the way can read what is sent. */
	val isPrivate: Boolean
		get() = scheme == "https" || host == "localhost" || (isAddress && runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false))

	/** Others would be looked up, and a name can lead anywhere. */
	private val isAddress: Boolean
		get() = ':' in host || host.all { it.isDigit() || it == '.' }

	override fun toString(): String {
		val name = if (':' in host) "[$host]" else host
		return if (port == portOf(scheme)) "$scheme://$name" else "$scheme://$name:$port"
	}

	companion object {
		private fun portOf(scheme: String) = if (scheme == "https") 443 else 80

		fun of(uri: URIish): Origin? = of(uri.scheme, uri.host, uri.port)

		fun of(url: URL): Origin? = of(url.protocol, url.host, url.port)

		private fun of(
			scheme: String?,
			host: String?,
			port: Int,
		): Origin? {
			if (scheme == null || host.isNullOrEmpty()) return null
			val name = scheme.lowercase()
			return Origin(name, host.lowercase().removeSurrounding("[", "]"), if (port > 0) port else portOf(name))
		}
	}
}

/**
 * A remote, and the [credentials] for it. They only go to the server that the config names, and only encrypted.
 * JGit sends them to whatever a redirect leads to.
 */
internal class RemoteAccess(
	private val remote: String,
	private val uri: URIish?,
	private val credentials: GitCredentials?,
) {
	private val origin = uri?.let(Origin::of)

	/** Where the remote is. */
	val server: String
		get() = origin?.toString().orEmpty()

	private val provider = credentials?.let(::Provider)

	/** Why the credentials were not given. */
	private var refusal: GitException? = null

	fun <C : TransportCommand<C, *>> applyTo(command: C): C =
		command
			.setCredentialsProvider(provider)
			.setTransportConfigCallback(::restrict)

	fun applyTo(transport: Transport) {
		transport.credentialsProvider = provider
		restrict(transport)
	}

	private fun restrict(transport: Transport) {
		if (transport is TransportHttp) {
			transport.setHttpConnectionFactory(Connections(transport.httpConnectionFactory ?: HttpTransport.getConnectionFactory()))
		}
	}

	/** What to tell instead of that a sign-in is needed, if one does not help. */
	fun refusalOf(): GitException? = refusal ?: if (origin != null && !origin.isPrivate) notEncrypted() else null

	private fun notEncrypted() = GitException.NotEncrypted(uri?.let(::withoutUser).orEmpty())

	private fun refusalFor(asking: Origin?): GitException? =
		when {
			asking == null || asking != origin -> GitException.OtherHost(remote)
			// The config was changed since the user typed them
			credentials?.server != null && credentials.server != server -> GitException.OtherHost(remote)
			!asking.isPrivate -> notEncrypted()
			else -> null
		}

	private inner class Provider(
		credentials: GitCredentials,
	) : CredentialsProvider() {
		private val given = UsernamePasswordCredentialsProvider(credentials.username, credentials.token)

		override fun isInteractive() = false

		override fun supports(vararg items: CredentialItem) = given.supports(*items)

		override fun get(
			uri: URIish,
			vararg items: CredentialItem,
		): Boolean {
			refusal = refusalFor(Origin.of(uri))
			return refusal == null && given.get(uri, *items)
		}
	}

	/** Leaves out the credentials that JGit keeps from the request before a redirect, and those in the URL. */
	private inner class Connections(
		private val all: HttpConnectionFactory,
	) : HttpConnectionFactory2 {
		override fun create(url: URL): HttpConnection = Connection(all.create(url))

		override fun create(
			url: URL,
			proxy: Proxy?,
		): HttpConnection = Connection(all.create(url, proxy))

		override fun newSession(): HttpConnectionFactory2.GitSession {
			val session = (all as? HttpConnectionFactory2)?.newSession()
			return object : HttpConnectionFactory2.GitSession {
				override fun configure(
					connection: HttpConnection,
					sslVerify: Boolean,
				): HttpConnection {
					// It only takes its own
					session?.configure((connection as Connection).actual, sslVerify)
					return connection
				}

				override fun close() {
					session?.close()
				}
			}
		}
	}

	private inner class Connection(
		val actual: HttpConnection,
	) : HttpConnection by actual {
		override fun setRequestProperty(
			key: String,
			value: String?,
		) {
			if (key.equals("Authorization", ignoreCase = true)) {
				refusalFor(Origin.of(actual.url))?.let {
					refusal = it
					return
				}
			}
			actual.setRequestProperty(key, value)
		}
	}
}
