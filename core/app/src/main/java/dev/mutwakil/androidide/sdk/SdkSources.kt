package dev.mutwakil.androidide.sdk

import android.util.Xml
import dev.mutwakil.androidide.projects.util.LibrarySources
import dev.mutwakil.androidide.utils.Environment
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.slf4j.LoggerFactory
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** The archive with the sources of [platform], such as `android-37.0`. */
data class SdkSourcePackage(
	val platform: String,
	val fileName: String,
	val size: Long,
	val sha1: String,
)

/**
 * Downloads the sources of Android platforms from Google's SDK repository. The archives stay packed, since
 * they take four times the space otherwise; [LibrarySources] reads them as they are.
 */
class SdkSources(
	private val sdk: File,
	private val archives: File,
	private val repository: String = REPOSITORY,
	private val client: OkHttpClient = OkHttpClient(),
) {
	/** The packages for the installed platforms whose sources are not on the device, the newest first. */
	fun findMissing(): List<SdkSourcePackage> {
		val installed =
			File(sdk, "platforms")
				.listFiles { file -> file.isDirectory }
				.orEmpty()
				.map { it.name }
				.filterNot(::hasSources)
		if (installed.isEmpty()) return emptyList()
		val packages = open("repository2-3.xml").use { response -> parse(response.body!!.byteStream()) }
		return packages.filter { it.platform in installed }.sortedWith(NEWEST_FIRST)
	}

	private fun hasSources(platform: String): Boolean =
		File(sdk, "sources/$platform").isDirectory || LibrarySources.isReadable(File(archives, "$platform.zip"))

	/**
	 * Downloads [source], and goes on where an interrupted download of it stopped. [onProgress] gets the
	 * bytes that are there; what it throws ends the download, and keeps them. A download waits until
	 * the one before it has let go of its files, which can be after it was cancelled.
	 */
	fun download(
		source: SdkSourcePackage,
		onProgress: (Long) -> Unit,
	) = synchronized(DOWNLOAD_LOCK) {
		if (!archives.isDirectory && !archives.mkdirs()) throw IOException("Cannot create $archives")
		// The name has the checksum, so that parts of another revision are never joined.
		val part = File(archives, "${source.platform}-${source.sha1}.part")
		archives.listFiles { file -> isPartOf(file, source.platform) && file != part }?.forEach(File::delete)
		if (part.length() > source.size) part.delete()
		if (part.length() < source.size) fetch(source, part, onProgress)
		if (part.length() != source.size || sha1(part) != source.sha1) {
			part.delete()
			throw IOException("The archive ${source.fileName} is damaged")
		}
		val target = File(archives, "${source.platform}.zip")
		if (!part.renameTo(target)) throw IOException("Cannot create $target")
		log.info("Downloaded {}", target)
	}

	/** The name of another platform can start with [platform] too. */
	private fun isPartOf(
		file: File,
		platform: String,
	) = file.extension == "part" && file.nameWithoutExtension.substringBeforeLast('-') == platform

	private fun fetch(
		source: SdkSourcePackage,
		part: File,
		onProgress: (Long) -> Unit,
	) {
		open(source.fileName, from = part.length()).use { response ->
			// A server that ignores the range sends the file from its start.
			val isRest = response.code == HTTP_PARTIAL
			var done = if (isRest) part.length() else 0
			onProgress(done)
			FileOutputStream(part, isRest).use { output ->
				val input = response.body!!.byteStream()
				val buffer = ByteArray(BUFFER_SIZE)
				while (true) {
					val count = input.read(buffer)
					if (count < 0) break
					done += count
					if (done > source.size) throw IOException("${source.fileName} is larger than expected")
					output.write(buffer, 0, count)
					onProgress(done)
				}
			}
		}
	}

	private fun open(
		fileName: String,
		from: Long = 0,
	): Response {
		val request = Request.Builder().url(repository + fileName)
		if (from > 0) request.header("Range", "bytes=$from-")
		val response = client.newCall(request.build()).execute()
		if (!response.isSuccessful) {
			response.close()
			throw IOException("$fileName: HTTP ${response.code}")
		}
		return response
	}

	private fun sha1(file: File): String {
		val digest = MessageDigest.getInstance("SHA-1")
		file.inputStream().use { input ->
			val buffer = ByteArray(BUFFER_SIZE)
			while (true) {
				val count = input.read(buffer)
				if (count < 0) break
				digest.update(buffer, 0, count)
			}
		}
		return digest.digest().joinToString("") { "%02x".format(it) }
	}

	companion object {
		private val log = LoggerFactory.getLogger(SdkSources::class.java)
		private val DOWNLOAD_LOCK = Any()
		private const val REPOSITORY = "https://dl.google.com/android/repository/"
		private const val PACKAGE_PREFIX = "sources;"
		private const val HTTP_PARTIAL = 206
		private const val BUFFER_SIZE = 64 * 1024

		private val NEWEST_FIRST =
			compareByDescending<SdkSourcePackage> { it.platform.removePrefix("android-").toDoubleOrNull() ?: 0.0 }

		/** For the SDK the IDE uses. */
		fun ofDevice() = SdkSources(Environment.ANDROID_HOME, Environment.SDK_SOURCES_DIR)

		/** The source packages in the repository's index. */
		internal fun parse(index: InputStream): List<SdkSourcePackage> {
			val parser = Xml.newPullParser()
			parser.setInput(index, null)
			val packages = mutableListOf<SdkSourcePackage>()
			var platform: String? = null
			val values = hashMapOf<String, String>()
			while (parser.next() != XmlPullParser.END_DOCUMENT) {
				if (parser.eventType == XmlPullParser.START_TAG) {
					when (parser.name) {
						"remotePackage" -> {
							platform = parser.getAttributeValue(null, "path")?.takeIf { it.startsWith(PACKAGE_PREFIX) }?.removePrefix(PACKAGE_PREFIX)
							values.clear()
						}

						"size", "checksum", "url" -> if (platform != null) values.putIfAbsent(parser.name, parser.nextText().trim())
					}
				} else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "remotePackage" && platform != null) {
					val size = values["size"]?.toLongOrNull()
					val sha1 = values["checksum"]
					val url = values["url"]
					// Both become file names.
					val isSafe = listOf(platform, url).all { it != null && SAFE_NAME.matches(it) } && sha1 != null && SHA1.matches(sha1)
					if (size != null && sha1 != null && url != null && isSafe) packages += SdkSourcePackage(platform, url, size, sha1.lowercase())
					platform = null
				}
			}
			return packages
		}

		private val SAFE_NAME = Regex("""[A-Za-z0-9][\w.-]*""")
		private val SHA1 = Regex("""[0-9A-Fa-f]{40}""")
	}
}
