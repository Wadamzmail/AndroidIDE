package dev.mutwakil.androidide.plugins.templates

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone
import java.util.zip.ZipFile

/**
 * Plugins build their templates on every activation (ADFA-7287). The same template must give the
 * same bytes, and building it again must leave the file alone.
 */
class AitTemplateBuilderTest {
	@get:Rule
	val tmp = TemporaryFolder()

	@Test
	fun everyEntryHasTheFixedTime() {
		val ait = template().build(tmp.newFolder())

		ZipFile(ait).use { zip ->
			val entries = zip.entries().toList()
			assertThat(entries).isNotEmpty()
			for (entry in entries) {
				assertWithMessage(entry.name).that(entry.time).isEqualTo(AitTemplateBuilder.fixedEntryTime())
			}
		}
	}

	@Test
	fun sameTemplateGivesTheSameBytesInAnotherTimeZone() {
		val zone = TimeZone.getDefault()
		try {
			// 17 hours apart in 1980.
			TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
			val tokyo = template().build(tmp.newFolder()).readBytes()
			TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
			val losAngeles = template().build(tmp.newFolder()).readBytes()

			assertWithMessage("the bytes differ between time zones").that(losAngeles.contentEquals(tokyo)).isTrue()
		} finally {
			TimeZone.setDefault(zone)
		}
	}

	@Test
	fun buildingAgainLeavesAnIdenticalFileAlone() {
		val dir = tmp.newFolder()
		val ait = template().build(dir)
		val old = 1_000_000_000_000L
		assertThat(ait.setLastModified(old)).isTrue()

		template().build(dir)

		assertWithMessage("the identical .ait was written again").that(ait.lastModified()).isEqualTo(old)
	}

	@Test
	fun buildingAChangedTemplateReplacesTheFile() {
		val dir = tmp.newFolder()
		val before = template().build(dir).length()

		// One byte changes and the length doesn't, so only a byte comparison sees the change.
		val ait = template(data = byteArrayOf(4, 5, 7)).build(dir)

		assertThat(ait.length()).isEqualTo(before)
		assertThat(entry(ait, "TestApp/data.bin")).isEqualTo(byteArrayOf(4, 5, 7))
	}

	@Test
	fun buildingOverAnUnreadableFileWritesIt() {
		val dir = tmp.newFolder()
		val ait = template().build(dir)
		ait.writeBytes(ByteArray(ait.length().toInt()))
		assertThat(ait.setReadable(false)).isTrue()
		assumeFalse("root can read any file", ait.canRead())

		template().build(dir)

		assertThat(ait.setReadable(true)).isTrue()
		assertThat(ait.readBytes().contentEquals(template().build(tmp.newFolder()).readBytes())).isTrue()
	}

	private fun template(data: ByteArray = byteArrayOf(4, 5, 6)) =
		AitTemplateBuilder("Test App")
			.description("A test template")
			.thumbnail(byteArrayOf(1, 2, 3))
			.addTextParameter("Package name", "NPM_NAME", "my-app")
			.addTemplateFile("README.md", "# {{ APP_NAME }}")
			.addStaticFile(".gitignore", "node_modules/")
			.addStaticFile("data.bin", data)

	private fun entry(
		ait: File,
		name: String,
	): ByteArray = ZipFile(ait).use { zip -> zip.getInputStream(zip.getEntry(name)).readBytes() }
}
