package dev.mutwakil.androidide.git.core

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.ConflictFile.Conflict
import dev.mutwakil.androidide.git.core.ConflictFile.Text
import org.junit.Test

class ConflictFileTest {
	private val text = "a\n<<<<<<< HEAD\nours\n=======\ntheirs\nmore\n>>>>>>> feature\nb\n"

	@Test
	fun `a conflict is taken apart`() {
		assertThat(ConflictFile.parse(text).parts)
			.containsExactly(
				Text(listOf("a")),
				Conflict(listOf("ours"), listOf("theirs", "more"), "HEAD", "feature"),
				Text(listOf("b", "")),
			).inOrder()
	}

	@Test
	fun `the chosen lines take the place of the conflict`() {
		val file = ConflictFile.parse(text)
		val conflict = file.conflicts.single()
		assertThat(file.resolve(listOf(conflict.ours))).isEqualTo("a\nours\nb\n")
		assertThat(file.resolve(listOf(conflict.theirs + conflict.ours))).isEqualTo("a\ntheirs\nmore\nours\nb\n")
		assertThat(file.resolve(listOf(emptyList()))).isEqualTo("a\nb\n")
	}

	@Test
	fun `the common version between the sides is left out`() {
		val file = ConflictFile.parse("<<<<<<< A\n1\n||||||| base\n0\n=======\n2\n>>>>>>> B")
		assertThat(file.conflicts.single()).isEqualTo(Conflict(listOf("1"), listOf("2"), "A", "B"))
	}

	@Test
	fun `what only looks like a conflict is text`() {
		for (other in listOf("a\n=======\nb", "<<<<<<< HEAD\na", "<<<<<<<<<< x\n=======\n>>>>>>> y")) {
			val file = ConflictFile.parse(other)
			assertThat(file.conflicts).isEmpty()
			assertThat(file.resolve(emptyList())).isEqualTo(other)
		}
	}

	@Test
	fun `line ends of Windows are kept`() {
		val file = ConflictFile.parse("a\r\n<<<<<<< HEAD\r\nx\r\n=======\r\ny\r\n>>>>>>> B\r\nb\r\n")
		assertThat(file.conflicts.single().oursLabel).isEqualTo("HEAD")
		assertThat(file.resolve(listOf(file.conflicts.single().theirs))).isEqualTo("a\r\ny\r\nb\r\n")
	}

	@Test
	fun `longer markers are those of a conflict if all have the same length`() {
		val lines = listOf("<<<<<<<<<< HEAD", "ours", "=======", "==========", "theirs", ">>>>>>>>>> feature")
		assertThat(ConflictFile.parse(lines.joinToString("\n")).parts)
			.containsExactly(Conflict(listOf("ours", "======="), listOf("theirs"), "HEAD", "feature"))
		assertThat(ConflictFile.parse(lines.dropLast(1).joinToString("\n", postfix = "\n>>>>>>> feature")).conflicts).isEmpty()
	}

	@Test
	fun `the lines of conflicts are found`() {
		val lines = (text + "<<<<<<< A\n1\n||||||| base\n0\n=======\n2\n>>>>>>> B").lines()
		assertThat(ConflictFile.find(lines)).containsExactly(ConflictFile.Place(1, 3, 3, 6), ConflictFile.Place(8, 10, 12, 14)).inOrder()
		assertThat(ConflictFile.labelOf(lines[6])).isEqualTo("feature")
		assertThat(ConflictFile.labelOf(lines[3])).isEmpty()
	}
}
