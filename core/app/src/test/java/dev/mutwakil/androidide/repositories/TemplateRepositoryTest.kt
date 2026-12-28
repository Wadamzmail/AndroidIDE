package dev.mutwakil.androidide.repositories

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.templates.impl.zip.AitTemplateReader
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TemplateRepositoryTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var installed: File
	private lateinit var downloads: File
	private lateinit var repository: TemplateRepository

	@Before
	fun setUp() {
		installed = folder.newFolder("templates")
		downloads = folder.newFolder("Download")
		repository = TemplateRepository({ installed }, downloads)
	}

	private fun archive(file: File) =
		file.apply {
			ZipOutputStream(outputStream()).use { zip ->
				for ((name, text) in mapOf(
					"templates.json" to """{"templates":[{"path":"demo"}]}""",
					"demo/template/template.json" to """{"name":"Demo"}""",
				)) {
					zip.putNextEntry(ZipEntry(name))
					zip.write(text.toByteArray())
				}
			}
		}

	private fun list() = runBlocking { repository.list() }

	@Test
	fun `an installed archive is listed, and the new project screen reads it`() {
		archive(templateArchiveFile(installed, "My templates"))

		assertThat(list().single().isInstalled).isTrue()
		assertThat(AitTemplateReader.readAll(installed).map { it.name }).containsExactly("Demo")
	}

	@Test
	fun `a file in Downloads is offered until it is installed`() {
		archive(File(downloads, "a.ait"))
		File(downloads, "broken.ait").writeText("not a zip")
		assertThat(list().map { it.file.name to it.isInstalled }).containsExactly("a.ait" to false)

		archive(templateArchiveFile(installed, "a"))
		assertThat(list().map { it.file.name to it.isInstalled }).containsExactly("a.ait" to true)
	}

	@Test
	fun `uninstalling removes the installed file and never the one in Downloads`() {
		archive(templateArchiveFile(installed, "a"))
		archive(File(downloads, "a.ait"))

		assertThat(runBlocking { repository.uninstall(list().single()) }).isTrue()
		val left = list().single()
		assertThat(left.isInstalled).isFalse()
		assertThat(runBlocking { repository.uninstall(left) }).isFalse()
		assertThat(left.file.exists()).isTrue()
	}
}
