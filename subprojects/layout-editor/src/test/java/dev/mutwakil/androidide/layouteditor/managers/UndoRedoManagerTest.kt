package dev.mutwakil.androidide.layouteditor.managers

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UndoRedoManagerTest {
	private val manager = UndoRedoManager(null, null).apply { reset("empty") }

	@Test
	fun `a change after an undo replaces what was undone`() {
		manager.addToHistory("button")
		assertThat(manager.undo()).isEqualTo("empty")

		manager.addToHistory("linear")

		assertThat(manager.isRedoEnabled).isFalse()
		assertThat(manager.undo()).isEqualTo("empty")
		assertThat(manager.isUndoEnabled).isFalse()
		assertThat(manager.redo()).isEqualTo("linear")
	}

	@Test
	fun `recording the state an undo went back to keeps the redo`() {
		manager.addToHistory("button")
		manager.undo()

		manager.addToHistory("empty")

		assertThat(manager.isUndoEnabled).isFalse()
		assertThat(manager.redo()).isEqualTo("button")
	}

	@Test
	fun `making the undone change again is a change`() {
		manager.addToHistory("button")
		manager.undo()

		manager.addToHistory("button")

		assertThat(manager.undo()).isEqualTo("empty")
	}

	@Test
	fun `undo and redo walk every change in order`() {
		listOf("a", "b", "c").forEach(manager::addToHistory)

		assertThat(listOf(manager.undo(), manager.undo(), manager.undo())).containsExactly("b", "a", "empty").inOrder()
		assertThat(listOf(manager.redo(), manager.redo(), manager.redo())).containsExactly("a", "b", "c").inOrder()
	}

	@Test
	fun `the oldest state goes when the history is full`() {
		(1..30).forEach { manager.addToHistory("$it") }

		var undone = 0
		while (manager.isUndoEnabled) {
			manager.undo()
			undone++
		}

		assertThat(undone).isEqualTo(18)
		assertThat(manager.redo()).isEqualTo("13")
	}
}
