package dev.mutwakil.androidide.filetree

import androidx.recyclerview.widget.ListUpdateCallback
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class RowChangesTest {
	private fun rows(
		ids: Iterable<Any>,
		isExpanded: (Any) -> Boolean = { false },
	) = ids.map { FileTreeRow(FileTreeNode("$it", "$it", 0, null), 0, isExpanded(it)) }

	/** Does what the list is told to do with [old], where null is a row that it asks for. */
	private class Shown(
		old: List<FileTreeRow>,
	) : ListUpdateCallback {
		val rows: MutableList<FileTreeRow?> = old.toMutableList()
		val told = mutableListOf<String>()

		override fun onInserted(
			position: Int,
			count: Int,
		) {
			told += "+$count at $position"
			rows.addAll(position, List(count) { null })
		}

		override fun onRemoved(
			position: Int,
			count: Int,
		) {
			told += "-$count at $position"
			rows.subList(position, position + count).clear()
		}

		override fun onMoved(
			from: Int,
			to: Int,
		) = error("Not used")

		override fun onChanged(
			position: Int,
			count: Int,
			payload: Any?,
		) {
			told += "$count at $position"
			for (i in position until position + count) rows[i] = null
		}
	}

	private fun told(
		old: List<FileTreeRow>,
		new: List<FileTreeRow>,
	): List<String> {
		val shown = Shown(old)
		RowChanges(old, new).tell(shown)
		assertThat(shown.rows.mapIndexed { i, row -> row ?: new[i] }).isEqualTo(new)
		return shown.told
	}

	@Test
	fun `opening a directory with very many files is one change, and so is closing it`() {
		val closed = rows(0 until 100)
		val open = rows((0..50) + (1000 until 51_000) + (51 until 100)) { it == 50 }

		assertThat(told(closed, open)).containsExactly("+50000 at 51", "1 at 50").inOrder()
		assertThat(told(open, closed)).containsExactly("-50000 at 51", "1 at 50").inOrder()
		assertThat(told(open, open)).isEmpty()
	}

	@Test
	fun `other rows take the place of very many`() {
		assertThat(told(rows(0 until 20_000), rows(30_000 until 50_000))).containsExactly("-20000 at 0", "+20000 at 0").inOrder()
	}

	@Test
	fun `any rows become any others`() {
		val random = Random(7)
		repeat(300) {
			fun some() = rows((0 until 40).filter { random.nextInt(3) > 0 }) { random.nextInt(4) == 0 }
			told(some(), some())
		}
	}
}
