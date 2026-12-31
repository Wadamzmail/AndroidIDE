package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.text.Content
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TextLinesTest {
	@Test
	fun `the lines are those of the editor`() {
		val texts = listOf("", "a", "\n", "a\n", "\n\n", "a\nb", "a\r\nb\r\n", "a\rb", "\r\r\n\n", "a\n\rb", "\r", "é\nب\n", "x\n".repeat(100))
		for (text in texts) {
			val content = Content(text)
			val lines = TextLines(text)

			assertThat(lines.lineCount).isEqualTo(content.lineCount)
			for (line in 0 until content.lineCount) {
				val start = content.indexer.getCharPosition(line, 0).index
				assertThat(lines.startOf(line)).isEqualTo(start)
				assertThat(lines.endOf(line)).isEqualTo(start + content.getColumnCount(line))
			}
		}
	}
}
