package dev.mutwakil.androidide.editor.schemes

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.editor.schemes.internal.parser.SchemeParser
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Properties

@RunWith(RobolectricTestRunner::class)
class BundledSchemesTest {
	private val schemes = File("src/main/assets/editor/schemes").listFiles { it.isDirectory }.orEmpty()

	private fun parse(dir: File): IDEColorScheme {
		val file = Properties().apply { File(dir, "scheme.prop").reader().use(::load) }.getProperty("scheme.file")
		return SchemeParser { File(dir, it) }.parse(File(dir, file), dir.name, dir.name.endsWith("-dark"))
	}

	@Test
	fun `the tags of documentation have a color in every scheme`() {
		assertThat(schemes).isNotEmpty()
		for (dir in schemes) {
			val styles = parse(dir).languages.getValue("java").getStyles()
			assertWithMessage(dir.name).that(styles.keys).containsAtLeast("comment.documentation", "comment.documentation.tag")
		}
	}

	@Test
	fun `the light and the dark scheme have the same Java styles`() {
		for (dark in schemes.filter { it.name.endsWith("-dark") }) {
			val light = File(dark.parentFile, dark.name.removeSuffix("-dark"))
			assertWithMessage(dark.name)
				.that(parse(dark).languages.getValue("java").getStyles().keys)
				.isEqualTo(parse(light).languages.getValue("java").getStyles().keys)
		}
	}
}
