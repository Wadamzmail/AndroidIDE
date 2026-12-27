package dev.mutwakil.androidide.plugins.manager.services

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.plugins.PluginPermission
import dev.mutwakil.androidide.utils.Environment
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Plugins register their templates on every activation (ADFA-7287). Registering an unchanged
 * template must leave the registered copy alone and report no change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdeTemplateServiceImplRegisterTest {
	private val previous = Environment.TEMPLATES_DIR
	private lateinit var templates: File
	private lateinit var pluginDir: File
	private var reloads = 0

	@Before
	fun pointTemplatesAtATempFolder() {
		val files = RuntimeEnvironment.getApplication().filesDir
		templates = File(files, "templates").apply { mkdirs() }
		pluginDir = File(files, "plugin").apply { mkdirs() }
		Environment.TEMPLATES_DIR = templates
	}

	@After
	fun restoreTemplatesFolder() {
		Environment.TEMPLATES_DIR = previous
	}

	@Test
	fun registeringAnUnchangedTemplateLeavesTheCopyAlone() {
		val ait = File(pluginDir, "Starter.ait").apply { writeText("v1") }
		val service = service()
		assertThat(service.registerTemplate(ait)).isTrue()
		val copy = File(templates, "plugin_com.example.my_Starter.ait")
		val old = 1_000_000_000_000L
		assertThat(copy.setLastModified(old)).isTrue()

		assertThat(service.registerTemplate(ait)).isTrue()

		assertWithMessage("the identical copy was written again").that(copy.lastModified()).isEqualTo(old)
		assertWithMessage("change reports").that(reloads).isEqualTo(1)
	}

	@Test
	fun registeringAChangedTemplateReplacesTheCopy() {
		val ait = File(pluginDir, "Starter.ait").apply { writeText("v1") }
		val service = service()
		service.registerTemplate(ait)

		ait.writeText("v2")
		assertThat(service.registerTemplate(ait)).isTrue()

		assertThat(File(templates, "plugin_com.example.my_Starter.ait").readText()).isEqualTo("v2")
		assertWithMessage("change reports").that(reloads).isEqualTo(2)
	}

	@Test
	fun registeringATemplateChangedOnlyInItsLastByteReplacesTheCopy() {
		// Longer than one comparison chunk, so the difference is in a later chunk.
		val bytes = ByteArray(20_000) { it.toByte() }
		val ait = File(pluginDir, "Starter.ait").apply { writeBytes(bytes) }
		val service = service()
		service.registerTemplate(ait)

		bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
		ait.writeBytes(bytes)
		assertThat(service.registerTemplate(ait)).isTrue()

		assertThat(File(templates, "plugin_com.example.my_Starter.ait").readBytes()).isEqualTo(bytes)
	}

	@Test
	fun registeringOverAnUnreadableCopyReplacesIt() {
		val ait = File(pluginDir, "Starter.ait").apply { writeText("v1") }
		val service = service()
		service.registerTemplate(ait)
		val copy = File(templates, "plugin_com.example.my_Starter.ait")
		assertThat(copy.setReadable(false)).isTrue()
		assumeFalse("root can read any file", copy.canRead())

		ait.writeText("v2")
		assertThat(service.registerTemplate(ait)).isTrue()

		assertThat(copy.readText()).isEqualTo("v2")
	}

	@Test
	fun registeringADeletedCopyAgainRestoresIt() {
		val ait = File(pluginDir, "Starter.ait").apply { writeText("v1") }
		val service = service()
		service.registerTemplate(ait)
		service.cleanupAllTemplates()

		assertThat(service.registerTemplate(ait)).isTrue()

		assertThat(File(templates, "plugin_com.example.my_Starter.ait").readText()).isEqualTo("v1")
	}

	private fun service() =
		IdeTemplateServiceImpl(
			"com.example.my",
			setOf(PluginPermission.FILESYSTEM_WRITE),
			{ reloads++ },
			{ listOf("com.example.my") },
		)
}
