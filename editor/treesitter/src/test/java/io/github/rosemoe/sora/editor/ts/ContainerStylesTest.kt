package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Parts are written as column to style. 0 is the style outside of any container. */
class ContainerStylesTest {
	private val containers = ContainerStyles(normalStyle = 0L)

	private fun parts(
		start: Int,
		end: Int,
	) = buildList { containers.forEachPart(start, end) { column, style -> add(column to style) } }

	@Test
	fun `text outside of a container is plain`() {
		assertThat(parts(2, 6)).containsExactly(2 to 0L)
	}

	@Test
	fun `there is nothing to style in no text`() {
		assertThat(parts(3, 3)).isEmpty()
	}

	@Test
	fun `text after the end of a container is plain again`() {
		containers.enter(end = 5, style = 1L)

		assertThat(parts(2, 9)).containsExactly(2 to 1L, 5 to 0L).inOrder()
	}

	@Test
	fun `a container inside another gives way to it at its end`() {
		containers.enter(end = 10, style = 1L)
		containers.enter(end = 6, style = 2L)

		assertThat(parts(4, 12)).containsExactly(4 to 2L, 6 to 1L, 10 to 0L).inOrder()
	}

	@Test
	fun `a container that has ended does not hide the one around it`() {
		containers.enter(end = 10, style = 1L)
		containers.enter(end = 4, style = 2L)
		// Another capture covers the text up to 6, past the end of the inner container.

		assertThat(parts(6, 8)).containsExactly(6 to 1L)
	}

	@Test
	fun `a container that goes on past the line styles all of it`() {
		containers.enter(end = 99, style = 1L)

		assertThat(parts(0, 7)).containsExactly(0 to 1L)
	}
}
