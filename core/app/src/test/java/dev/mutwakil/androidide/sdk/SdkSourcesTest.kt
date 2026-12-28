package dev.mutwakil.androidide.sdk

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SdkSourcesTest {
	@get:Rule
	val temp = TemporaryFolder()

	private val content = ByteArray(300_000) { (it * 31).toByte() }
	private val sha1 = MessageDigest.getInstance("SHA-1").digest(content).joinToString("") { "%02x".format(it) }
	private val source = SdkSourcePackage("android-37.0", "source-37.0_r02.zip", content.size.toLong(), sha1)

	/** The `Range` headers of the requests for the archive; null for one without. */
	private val ranges = mutableListOf<String?>()
	private var supportsRanges = true
	private var served = content
	private lateinit var server: HttpServer

	private val sdk by lazy { temp.newFolder("sdk") }
	private val archives by lazy { File(temp.root, "archives") }
	private val sources by lazy { SdkSources(sdk, archives, "http://127.0.0.1:${server.address.port}/") }
	private val target get() = File(archives, "android-37.0.zip")

	private fun remotePackage(
		path: String,
		url: String,
	) = """<remotePackage path="$path"><display-name>x</display-name><archives><archive><complete><size>${content.size}</size>
		<checksum type="sha1">$sha1</checksum><url>$url</url></complete></archive></archives></remotePackage>"""

	private val index get() =
		"""<?xml version='1.0' encoding='utf-8'?><sdk:sdk-repository xmlns:sdk="http://schemas.android.com/sdk/android/repo/repository2/03">
		${remotePackage("platforms;android-37.0", "platform-37.0.zip")}
		${remotePackage("sources;android-36", "source-36_r01.zip")}
		${remotePackage("sources;android-37.0", "source-37.0_r02.zip")}
		${remotePackage("sources;android-35", "source-35_r01.zip")}
		${remotePackage("sources;../../evil", "source-1.zip")}
		</sdk:sdk-repository>"""

	@Before
	fun startServer() {
		server =
			HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
				createContext("/repository2-3.xml") { exchange ->
					val bytes = index.toByteArray()
					exchange.sendResponseHeaders(200, bytes.size.toLong())
					exchange.responseBody.use { it.write(bytes) }
				}
				createContext("/source-37.0_r02.zip") { exchange ->
					val range = exchange.requestHeaders.getFirst("Range")
					ranges += range
					val from = if (supportsRanges && range != null) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
					exchange.sendResponseHeaders(if (from > 0) 206 else 200, (served.size - from).toLong())
					exchange.responseBody.use { it.write(served, from, served.size - from) }
				}
				start()
			}
	}

	@After
	fun stopServer() = server.stop(0)

	private fun install(vararg directories: String) = directories.forEach { File(sdk, it).mkdirs() }

	/** Downloads until some bytes are there, then stops as a cancelled service does. */
	private fun interrupt() {
		assertThrows(IllegalStateException::class.java) { sources.download(source) { if (it > 0) error("cancelled") } }
	}

	@Test
	fun `offers the sources of installed platforms that are not here yet`() {
		install("platforms/android-36", "platforms/android-37.0", "platforms/android-35", "sources/android-35", "platforms/android-99")

		assertThat(sources.findMissing().map { it.platform }).containsExactly("android-37.0", "android-36").inOrder()
		assertThat(sources.findMissing().first()).isEqualTo(source)

		archives.mkdirs()
		target.writeText("damaged")
		assertThat(sources.findMissing().map { it.platform }).contains("android-37.0")
		ZipOutputStream(target.outputStream()).use { it.putNextEntry(ZipEntry("src/")) }
		assertThat(sources.findMissing().map { it.platform }).containsExactly("android-36")
	}

	@Test
	fun `the repository's names cannot leave the directory`() {
		assertThat(SdkSources.parse(index.byteInputStream()).map { it.platform }).containsExactly("android-36", "android-37.0", "android-35")
	}

	@Test
	fun `downloads the archive and tells the progress`() {
		val progress = mutableListOf<Long>()
		sources.download(source) { progress += it }

		assertThat(target.readBytes()).isEqualTo(content)
		assertThat(progress).isInOrder()
		assertThat(progress.last()).isEqualTo(source.size)
		assertThat(archives.list()).asList().containsExactly("android-37.0.zip")
	}

	@Test
	fun `goes on where an interrupted download stopped`() {
		interrupt()
		assertThat(target.exists()).isFalse()
		val there = archives.listFiles()!!.single().length()

		sources.download(source) {}

		assertThat(there).isGreaterThan(0)
		assertThat(ranges).containsExactly(null, "bytes=$there-").inOrder()
		assertThat(target.readBytes()).isEqualTo(content)
	}

	@Test
	fun `the rest of another revision is removed`() {
		archives.mkdirs()
		File(archives, "android-37.0-0123.part").writeText("old")

		sources.download(source) {}

		assertThat(archives.list()).asList().containsExactly("android-37.0.zip")
	}

	@Test
	fun `the files of a platform whose name starts the same are kept`() {
		archives.mkdirs()
		val others = listOf("android-37.0-ext1.zip", "android-37.0-ext1-$sha1.part")
		others.forEach { File(archives, it).writeText("other") }

		sources.download(source) {}

		assertThat(archives.list()).asList().containsExactly("android-37.0.zip", *others.toTypedArray())
	}

	@Test
	fun `a second download waits for the first to let go`() {
		val isRunning = CountDownLatch(1)
		val mayEnd = CountDownLatch(1)
		val hasEnded = AtomicBoolean()
		val first =
			thread {
				runCatching {
					sources.download(source) {
						isRunning.countDown()
						mayEnd.await()
						hasEnded.set(true)
						error("cancelled")
					}
				}
			}
		isRunning.await()
		val second = thread { sources.download(source) { assertThat(hasEnded.get()).isTrue() } }
		second.join(200)
		assertThat(target.exists()).isFalse()

		mayEnd.countDown()
		first.join()
		second.join()

		assertThat(target.readBytes()).isEqualTo(content)
	}

	@Test
	fun `starts over when the server cannot go on`() {
		interrupt()
		supportsRanges = false

		sources.download(source) {}

		assertThat(target.readBytes()).isEqualTo(content)
	}

	@Test
	fun `a damaged archive is not kept`() {
		served = content.copyOf().also { it[7] = 0 }

		assertThrows(IOException::class.java) { sources.download(source) {} }

		assertThat(archives.list()).isEmpty()
	}
}
