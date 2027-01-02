package dev.mutwakil.androidide.git

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.git.core.DiffBuilder
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.core.models.FileChange
import dev.mutwakil.androidide.git.core.models.GitCommit
import dev.mutwakil.androidide.git.core.models.GitTag
import dev.mutwakil.androidide.git.core.models.RebaseAction
import dev.mutwakil.androidide.git.core.models.RebaseStep
import org.junit.Test

/** The trees, diffs and rebase plans that the lists of the git window show. */
class GitListsTest {
	private val changes = listOf("app/src/B.kt", "app/src/a.kt", "app/src/ui/C.kt", "README.md").map { FileChange(it, ChangeType.MODIFIED) }
	private val groups = listOf(ChangeGroup("changes", "Changes", changes), ChangeGroup("empty", "Empty", emptyList()))

	private fun labels(
		byDirectory: Boolean,
		collapsed: Set<String> = emptySet(),
	) = ChangeTree.rows(groups, byDirectory, collapsed).map { "  ".repeat(it.depth) + it.label }

	@Test
	fun `a tag that is called like another ref has its full name`() {
		fun refsOf(vararg names: String) = GitUiState(tags = names.map { GitTag(it, "", null) }).otherRefs

		assertThat(refsOf("v1", "HEADER-1", "release/heads/1")).containsExactly("v1", "HEADER-1", "release/heads/1")
		assertThat(refsOf("HEAD", "ORIG_HEAD", "heads/main", "tags/v1", "refs/v1"))
			.containsExactly("refs/tags/HEAD", "refs/tags/ORIG_HEAD", "refs/tags/heads/main", "refs/tags/tags/v1", "refs/tags/refs/v1")
	}

	@Test
	fun `collapsing all rows includes those that are not shown`() {
		val changes = listOf("a/b/one", "a/two", "c/three").map { FileChange(it, ChangeType.MODIFIED) }
		val groups = listOf(ChangeGroup("changes", "Changes", changes))

		val keys = ChangeTree.keysToCollapse(groups, byDirectory = true)
		assertThat(ChangeTree.rows(groups, byDirectory = true, keys).map { it.key }).containsExactly("changes")
		// As they were opened one by one, each is still closed below the one above
		val opened = ChangeTree.rows(groups, byDirectory = true, keys - "changes").filter { it.kind == ChangeRow.Kind.DIRECTORY }
		assertThat(opened.map { it.label to it.isCollapsed }).containsExactly("a" to true, "c" to true)
		val below = ChangeTree.rows(groups, byDirectory = true, keys - "changes" - opened.first().key).single { it.label == "b" }
		assertThat(below.isCollapsed).isTrue()
	}

	@Test
	fun `files are sorted without directories`() {
		assertThat(labels(byDirectory = false)).containsExactly("Changes", "  a.kt", "  B.kt", "  C.kt", "  README.md").inOrder()
	}

	@Test
	fun `directories with one directory in them share a row`() {
		assertThat(labels(byDirectory = true))
			.containsExactly("Changes", "  app/src", "    ui", "      C.kt", "    a.kt", "    B.kt", "  README.md")
			.inOrder()
	}

	@Test
	fun `collapsed rows hide what is in them, and still count it`() {
		val rows = ChangeTree.rows(groups, byDirectory = true, setOf("changes:app/src/"))
		assertThat(rows.map { it.label }).containsExactly("Changes", "app/src", "README.md").inOrder()
		assertThat(rows[1].changes).hasSize(3)
		assertThat(rows[1].isCollapsed).isTrue()
		assertThat(labels(byDirectory = true, setOf("changes"))).containsExactly("Changes")
	}

	private fun diff(
		old: String,
		new: String,
	) = DiffBuilder.build(old.toByteArray(), new.toByteArray())

	@Test
	fun `replaced lines are next to each other, side by side`() {
		val rows = DiffRows.sideBySide(diff("a\nb\nc\n", "a\nB\nnew\nc\n"))
		val texts = rows.map { row -> (row as DiffRow.Sides).run { old?.line?.text to new?.line?.text } }
		assertThat(texts).containsExactly("a" to "a", "b" to "B", null to "new", "c" to "c").inOrder()
	}

	@Test
	fun `only replaced lines are modified`() {
		fun modified(
			old: String,
			new: String,
		) = DiffRows.unified(diff(old, new)).filterIsInstance<DiffRow.Single>().filter { it.isModified }.map { it.line.text }
		assertThat(modified("a\nb\n", "a\nc\n")).containsExactly("b", "c")
		assertThat(modified("a\n", "a\nc\n")).isEmpty()
	}

	@Test
	fun `changes far from each other have a gap between them`() {
		val lines = (1..30).map { "$it" }
		val rows = DiffRows.unified(diff(lines.joinToString("\n"), lines.map { if (it in setOf("2", "28")) "x" else it }.joinToString("\n")))
		assertThat(rows.count { it == DiffRow.Gap }).isEqualTo(1)
		assertThat(DiffRows.changeStarts(rows)).hasSize(2)
	}

	private fun step(
		name: String,
		action: RebaseAction = RebaseAction.PICK,
	) = RebaseStep(GitCommit(name, name, "", "", name, 0, emptyList(), false), action)

	@Test
	fun `the first commit that is kept cannot be squashed`() {
		val plan = RebasePlan(listOf(step("a"), step("b"), step("c")))
		assertThat(plan.isValid).isTrue()
		assertThat(plan.withAction(0, RebaseAction.SQUASH).isValid).isFalse()
		assertThat(plan.withAction(0, RebaseAction.DROP).withAction(1, RebaseAction.FIXUP).isValid).isFalse()
		assertThat(plan.withAction(1, RebaseAction.SQUASH).move(1, 0).isValid).isFalse()
	}

	@Test
	fun `a squashed commit starts with the messages of all that go together`() {
		val plan = RebasePlan(listOf(step("a"), step("b"), step("c", RebaseAction.FIXUP), step("d", RebaseAction.DROP), step("e", RebaseAction.SQUASH)))
		assertThat(plan.defaultMessage(4)).isEqualTo("b\n\ne")
		assertThat(plan.defaultMessage(1)).isEqualTo("b")

		val squashes = plan.withAction(2, RebaseAction.SQUASH)
		assertThat(squashes.defaultMessage(4)).isEqualTo("b\n\nc\n\ne")
		// What was typed for a squash has the messages before it
		assertThat(squashes.withMessage(2, squashes.defaultMessage(2)).defaultMessage(4)).isEqualTo("b\n\nc\n\ne")
	}

	@Test
	fun `a watermark is added once`() {
		assertThat(withWatermark(" Fix ", "Made here")).isEqualTo("Fix\n\nMade here")
		assertThat(withWatermark("Fix\n\nmade HERE", "Made here")).isEqualTo("Fix\n\nmade HERE")
		assertThat(withWatermark("Fix", null)).isEqualTo("Fix")
	}
}
