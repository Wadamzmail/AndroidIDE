package dev.mutwakil.androidide.editor.utils

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.editor.utils.ContentReadWrite.writeTo
import io.github.rosemoe.sora.text.Content
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lines are written in chunks, so lines around and far over a chunk's size must come out whole. */
@RunWith(RobolectricTestRunner::class)
class ContentReadWriteTest {
	@get:Rule
	val temp = TemporaryFolder()

	private fun written(text: String): String {
		val file = temp.newFile()
		Content(text).writeTo(file)
		return file.readText()
	}

	@Test
	fun `lines of any length are written whole`() {
		val lengths = listOf(0, 1, DEFAULT_BUFFER_SIZE - 1, DEFAULT_BUFFER_SIZE, DEFAULT_BUFFER_SIZE + 1, 100_000)
		val text = lengths.joinToString("\n") { length -> String(CharArray(length) { 'a' + it % 26 }) }

		assertThat(written(text)).isEqualTo(text)
	}

	@Test
	fun `a character split between two chunks is kept`() {
		val text = "a".repeat(DEFAULT_BUFFER_SIZE - 1) + "\uD83D\uDE00" + "\r\nend"

		assertThat(written(text)).isEqualTo(text)
	}
}
