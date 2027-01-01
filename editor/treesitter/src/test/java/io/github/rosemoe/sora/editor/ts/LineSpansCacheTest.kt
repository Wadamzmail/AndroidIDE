package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.text.CharPosition
import io.mockk.mockk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LineSpansCacheTest {
	private val cache = LineSpansCache()
	private val generators = mutableListOf<LineSpansGenerator>()

	private fun generator() =
		LineSpansGenerator(
			tree = mockk(relaxed = true),
			lineCount = 4,
			text = TextLines("val one\nval two\nval three\nval four"),
			theme = mockk(relaxed = true),
			languageSpec = mockk(relaxed = true),
			scopedVariables = mockk(relaxed = true),
			spanFactory = mockk(relaxed = true),
			requestRedraw = {},
			cache = cache,
			// Nothing is analyzed, as that could end between two reads
			executor = {},
		).also { generators += it }

	private fun spans(vararg styles: Pair<Int, Long>): MutableList<Span> =
		styles.mapTo(ArrayList()) { (column, style) -> SpanFactory.obtain(column, style) }

	private fun LineSpansGenerator.shown(line: Int) = read().getSpansOnLine(line).map { it.column to it.style }

	/** What the editor draws right after a letter is typed, before any line is analyzed again. */
	@Test
	fun `lines keep their colors when an edit makes a new generator`() {
		val old = generator().also { it.show() }
		for (line in 0..3) cache.put(line, spans(0 to 7L, 3 to 8L), by = old)

		old.adjustOnInsert(CharPosition(1, 0, 8), CharPosition(1, 1, 9))
		assertThat(old.shown(1)).containsExactly(0 to 7L, 4 to 8L).inOrder()

		cache.finishEdit()
		val new = generator().also { it.show() }
		old.destroy()

		assertThat(new.shown(0)).containsExactly(0 to 7L, 3 to 8L).inOrder()
		assertThat(new.shown(1)).containsExactly(0 to 7L, 4 to 8L).inOrder()
		new.destroy()
	}

	@Test
	fun `a generator that was replaced adds no lines`() {
		val old = Any()
		val new = Any()
		cache.takeOver(old)
		assertThat(cache.put(0, spans(0 to 1L), by = old)).isTrue()
		assertThat(cache[0]!!.isCurrent).isTrue()

		cache.takeOver(new)
		assertThat(cache[0]!!.isCurrent).isFalse()
		assertThat(cache.put(0, spans(0 to 2L), by = old)).isFalse()
		assertThat(cache.put(1, spans(0 to 2L), by = new)).isTrue()

		assertThat(cache[0]!!.spans.single().style).isEqualTo(1L)
		assertThat(cache[1]!!.isCurrent).isTrue()
	}

	/** An analysis can end just when the text is edited. Its spans are of the text before that. */
	@Test
	fun `spans of the text before an edit do not replace those that moved with it`() {
		val generator = generator().also { it.show() }
		cache.put(1, spans(0 to 7L, 3 to 8L), by = generator)

		generator.adjustOnInsert(CharPosition(1, 0, 8), CharPosition(1, 1, 9))

		assertThat(cache.put(1, spans(0 to 7L, 3 to 8L), by = generator)).isFalse()
		assertThat(generator.shown(1)).containsExactly(0 to 7L, 4 to 8L).inOrder()
		generator.destroy()
	}

	/** The editor asks for spans between moving the lines and telling the analyzer, which can end just then. */
	@Test
	fun `an analysis that ends in the middle of an edit adds no lines`() {
		cache.takeOver(this)
		cache.put(1, spans(0 to 7L, 3 to 8L), by = this)
		cache.adjustOnInsert(CharPosition(1, 0, 8), CharPosition(1, 1, 9))

		assertThat(cache.put(1, spans(0 to 7L, 3 to 8L), by = this)).isFalse()

		val before = Any().also { cache.takeOver(it) }
		assertThat(cache.put(1, spans(0 to 7L, 3 to 8L), by = before)).isFalse()

		cache.finishEdit()
		val after = Any().also { cache.takeOver(it) }
		assertThat(cache.put(1, spans(0 to 7L, 4 to 8L), by = after)).isTrue()
	}

	/** An owner has the whole text of the file, and each edit makes another one. */
	@Test
	fun `what is kept of a line has no reference to the owner that made it`() {
		val line = LineSpansCache::class.java.declaredClasses.single { it.simpleName == "Line" }

		assertThat(line.declaredFields.map { it.type }).containsExactly(List::class.java, Int::class.javaPrimitiveType)
	}

	/** An update of the editor waits for the main thread, which can be in the middle of an edit. */
	@Test
	fun `a line that moves before the editor takes the update is drawn in its new place`() {
		cache.takeOver(this)
		for (line in 0..3) cache.put(line, spans(0 to 1L), by = this)
		cache.takeChangedLines()
		cache.put(2, spans(0 to 9L), by = this)
		val update = ChangedLines(cache)

		cache.adjustOnInsert(CharPosition(0, 0, 0), CharPosition(1, 0, 1))

		assertThat(update.isInRange(3)).isTrue()
		assertThat(cache.hasChangedLines).isFalse()
	}

	@Test
	fun `the lines after added or removed ones move`() {
		cache.takeOver(this)
		for (line in 0..3) cache.put(line, spans(0 to line + 1L), by = this)
		fun styles() = (0..5).map { cache[it]?.spans?.single()?.style }

		cache.adjustOnInsert(CharPosition(1, 7, 15), CharPosition(3, 0, 17))
		assertThat(styles()).containsExactly(1L, 2L, null, 2L, 3L, 4L).inOrder()

		cache.adjustOnDelete(CharPosition(1, 7, 15), CharPosition(3, 0, 17))
		assertThat(styles()).containsExactly(1L, 2L, 3L, 4L, null, null).inOrder()
	}
}
