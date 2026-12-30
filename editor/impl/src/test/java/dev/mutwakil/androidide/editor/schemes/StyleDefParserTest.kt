package dev.mutwakil.androidide.editor.schemes

import com.google.common.truth.Truth.assertThat
import com.google.gson.stream.JsonReader
import dev.mutwakil.androidide.editor.schemes.internal.parser.parseStyleDef
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
class StyleDefParserTest {
	@Test
	fun `what a newer version added to a style is skipped`() {
		val json = """{ "future": "@x", "fg": "#ff0000", "nested": { "a": [1, 2] }, "italic": true }"""

		val style = IDEColorScheme(File("scheme.json"), "test").parseStyleDef(JsonReader(StringReader(json)))

		assertThat(style.italic).isTrue()
		assertThat(style.fg).isNotEqualTo(0)
	}
}
