package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Spans are written as column to style. */
@RunWith(RobolectricTestRunner::class)
class SpanShiftsTest {
	private val line = spans(0 to 1L, 4 to 2L, 8 to 3L)

	private fun spans(vararg spans: Pair<Int, Long>) = spans.map { (column, style) -> SpanFactory.obtain(column, style) }

	private fun List<Span>.described() = map { it.column to it.style }

	@Test
	fun `an insert moves the spans behind it`() {
		assertThat(spansAfterInsert(line, 5, 7).described()).containsExactly(0 to 1L, 4 to 2L, 10 to 3L).inOrder()
	}

	@Test
	fun `an insert at the start leaves a span there`() {
		assertThat(spansAfterInsert(line, 0, 2).described()).containsExactly(0 to 1L, 6 to 2L, 10 to 3L).inOrder()
	}

	@Test
	fun `a delete moves the spans behind it`() {
		assertThat(spansAfterDelete(line, 1, 3).described()).containsExactly(0 to 1L, 2 to 2L, 6 to 3L).inOrder()
	}

	@Test
	fun `a delete over several spans keeps the last one's style`() {
		assertThat(spansAfterDelete(line, 0, 9).described()).containsExactly(0 to 3L)
		assertThat(spansAfterDelete(line, 3, 8).described()).containsExactly(0 to 1L, 3 to 3L).inOrder()
	}

	@Test
	fun `the given spans are not changed`() {
		spansAfterInsert(line, 0, 2)
		spansAfterDelete(line, 0, 5)
		assertThat(line.described()).containsExactly(0 to 1L, 4 to 2L, 8 to 3L).inOrder()
	}
}
