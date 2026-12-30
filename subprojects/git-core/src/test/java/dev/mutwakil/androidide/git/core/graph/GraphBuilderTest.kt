package dev.mutwakil.androidide.git.core.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GraphBuilderTest {
	private val graph = GraphBuilder()

	private fun lines(lines: List<GraphLine>) = lines.map { it.from to it.to }

	@Test
	fun `commits in a line stay on one lane`() {
		val first = graph.add("c", listOf("b"))
		val last = graph.add("b", emptyList())

		assertThat(first).isEqualTo(GraphRow(0, 0, emptyList(), listOf(GraphLine(0, 0, 0))))
		assertThat(last).isEqualTo(GraphRow(0, 0, listOf(GraphLine(0, 0, 0)), emptyList()))
	}

	@Test
	fun `a merge opens a lane that closes at the common parent`() {
		val merge = graph.add("m", listOf("a", "b"))
		val b = graph.add("b", listOf("base"))
		val a = graph.add("a", listOf("base"))
		val base = graph.add("base", emptyList())

		assertThat(lines(merge.bottom)).containsExactly(0 to 0, 0 to 1)
		assertThat(b.lane).isEqualTo(1)
		assertThat(lines(b.top)).containsExactly(0 to 0, 1 to 1)
		assertThat(a.lane).isEqualTo(0)
		assertThat(lines(a.bottom)).containsExactly(0 to 0, 1 to 1)
		assertThat(lines(base.top)).containsExactly(0 to 0, 1 to 0)
		assertThat(base.bottom).isEmpty()
		assertThat(merge.color).isEqualTo(a.color)
		assertThat(b.color).isNotEqualTo(a.color)
	}

	@Test
	fun `a second branch starts on a lane of its own, and a free lane is used again`() {
		graph.add("x", listOf("base"))
		val y = graph.add("y", listOf("base"))
		graph.add("base", listOf("root"))
		val z = graph.add("z", listOf("root"))

		assertThat(y.lane).isEqualTo(1)
		assertThat(y.top.map { it.from }).containsExactly(0)
		assertThat(z.lane).isEqualTo(1)
	}

	@Test
	fun `each line goes on where the one of the row before ended`() {
		val rows =
			listOf(
				"h" to listOf("g", "e"),
				"g" to listOf("f"),
				"f" to listOf("d", "e"),
				"e" to listOf("c"),
				"d" to listOf("c"),
				"c" to emptyList(),
			).map { (hash, parents) -> graph.add(hash, parents) }

		rows.zipWithNext { above, below ->
			assertThat(below.top.map { it.from to it.color }.toSet()).isEqualTo(above.bottom.map { it.to to it.color }.toSet())
		}
		assertThat(rows.last().bottom).isEmpty()
	}
}
