package dev.mutwakil.androidide.templates.impl.zip

import com.google.gson.Gson
import org.slf4j.LoggerFactory
import java.io.File
import java.util.zip.ZipFile

object CgtTemplateReader {
	private val log = LoggerFactory.getLogger(CgtTemplateReader::class.java)
	private val gson = Gson()

	/** The templates of every archive in [directory]. A broken archive or template is skipped. */
	fun readAll(directory: File): List<CgtTemplateInfo> =
		directory
			.listFiles { file -> file.isFile && file.extension.equals(CgtFormat.EXTENSION, ignoreCase = true) }
			.orEmpty()
			.sortedBy { it.name }
			.flatMap(::read)

	fun read(archive: File): List<CgtTemplateInfo> =
		try {
			ZipFile(archive).use { zip ->
				val index = requireNotNull(zip.text(CgtFormat.ARCHIVE_JSON)) { "${CgtFormat.ARCHIVE_JSON} is missing" }
				gson
					.fromJson(index, TemplatesIndex::class.java)
					?.templates
					.orEmpty()
					.mapNotNull { reference -> readTemplate(archive, zip, reference) }
			}
		} catch (e: Exception) {
			log.error("Failed to load templates from {}", archive, e)
			emptyList()
		}

	private fun readTemplate(
		archive: File,
		zip: ZipFile,
		reference: TemplateRef,
	): CgtTemplateInfo? {
		val path = reference.path?.takeIf { it.isNotBlank() }
		if (path == null || reference.experimental) return null
		return try {
			val meta = zip.text("$path/${CgtFormat.META_FOLDER}/${CgtFormat.META_JSON}") ?: return null
			val thumbnail =
				zip.getEntry("$path/${CgtFormat.META_FOLDER}/${CgtFormat.META_THUMBNAIL}")?.let { entry ->
					zip.getInputStream(entry).use { it.readBytes() }
				}
			CgtTemplateInfo(archive, path, gson.fromJson(meta, TemplateJson::class.java), thumbnail)
		} catch (e: Exception) {
			log.error("Failed to load template {} of {}", path, archive, e)
			null
		}
	}

	private fun ZipFile.text(name: String): String? =
		getEntry(name)?.let { entry -> getInputStream(entry).bufferedReader().use { it.readText() } }
}
