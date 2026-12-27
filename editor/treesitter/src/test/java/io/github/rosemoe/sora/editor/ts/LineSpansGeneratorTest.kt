package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.mockk.mockk
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LineSpansGeneratorTest {
	private val generator =
		LineSpansGenerator(
			tree = mockk(relaxed = true),
			lineCount = 2,
			text = Content("one\ntwo"),
			theme = mockk(relaxed = true),
			languageSpec = mockk(relaxed = true),
			scopedVariables = mockk(relaxed = true),
			spanFactory = mockk(relaxed = true),
			requestRedraw = {},
		)

	@After
	fun destroy() = generator.destroy()

	/** The editor does, between telling the spans of an insert and telling the analyzer. */
	@Test
	fun `lines that were just added have spans`() {
		generator.adjustOnInsert(CharPosition(1, 3, 7), CharPosition(3, 0, 9))

		assertThat(generator.lineCount).isEqualTo(4)
		for (line in 0..3) assertThat(generator.read().getSpansOnLine(line)).isNotEmpty()
	}

	@Test
	fun `a line out of range has a span`() {
		generator.adjustOnDelete(CharPosition(0, 0, 0), CharPosition(1, 0, 4))

		assertThat(generator.lineCount).isEqualTo(1)
		assertThat(generator.read().getSpansOnLine(5)).hasSize(1)
	}
}
