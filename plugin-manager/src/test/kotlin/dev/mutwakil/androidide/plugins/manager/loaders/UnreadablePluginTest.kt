package dev.mutwakil.androidide.plugins.manager.loaders

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The files in `resources/plugins` are packages with nothing but a manifest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnreadablePluginTest {
	@get:Rule
	val folder = TemporaryFolder()

	private fun file(name: String): File =
		folder.newFile(name).apply { writeBytes(this@UnreadablePluginTest.javaClass.getResource("/plugins/$name")!!.readBytes()) }

	private fun loader(file: File) = PluginLoader(RuntimeEnvironment.getApplication(), file)

	private fun reason(file: File): UnreadablePluginException {
		assertThat(loader(file).getPluginMetadata()).isNull()
		return loader(file).unreadableReason()
	}

	@Test
	fun `a plugin with a three part minimum version is read`() {
		assertThat(loader(file("plugin.aip")).getPluginMetadata()?.minIdeVersion).isEqualTo("2.14.0")
	}

	@Test
	fun `a plugin for a newer Android names the version it needs`() {
		val reason = reason(file("newer-android.aip")) as UnreadablePluginException.NeedsNewerAndroid
		assertThat(reason.requiredApi).isEqualTo(99)
	}

	@Test
	fun `a download that stopped is incomplete`() {
		val file = file("plugin.aip")
		file.writeBytes(file.readBytes().let { it.copyOf(it.size * 2 / 3) })
		assertThat(reason(file)).isInstanceOf(UnreadablePluginException.Incomplete::class.java)
	}

	@Test
	fun `a package without metadata is not a plugin`() {
		assertThat(reason(file("no-metadata.aip"))).isInstanceOf(UnreadablePluginException.NotAPlugin::class.java)
	}
}
