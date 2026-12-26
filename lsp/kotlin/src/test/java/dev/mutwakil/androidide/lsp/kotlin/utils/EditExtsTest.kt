package dev.mutwakil.androidide.lsp.kotlin.utils

import dev.mutwakil.androidide.lsp.kotlin.compiler.read
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.models.TextEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for [insertImport]: the sorted-insertion + dedup logic the Add-import action relies on. */
class EditExtsTest : KtLspTest() {
	private val nl = System.lineSeparator()

	private fun insert(
		source: String,
		fqn: String,
	): List<TextEdit> {
		val ktFile = createSourceFile("Main.kt", source)
		return env.project.read { insertImport(ktFile, fqn) }
	}

	@Test
	fun `inserts before the first import that sorts after it`() {
		val edit =
			insert(
				"""
				package p
				import a.A
				import c.C
				""".trimIndent(),
				"b.B",
			).single()
		// Pure insertion at the start of `import c.C` (line 2, col 0).
		assertEquals(edit.range.start, edit.range.end)
		assertEquals(2, edit.range.start.line)
		assertEquals(0, edit.range.start.column)
		assertEquals("import b.B$nl", edit.newText)
	}

	@Test
	fun `a file without a package gets the import on a line of its own`() {
		for (source in listOf("class Main", "@file:JvmName(\"X\")\n\nclass Main", "// note\nclass Main")) {
			val edit = insert(source, "a.A").single()
			val lines = source.lines().toMutableList()
			val line = lines[edit.range.start.line]
			lines[edit.range.start.line] = line.substring(0, edit.range.start.column) + edit.newText + line.substring(edit.range.start.column)
			assertTrue(lines.joinToString("\n"), "import a.A" in lines.joinToString("\n").lines())
			assertTrue(lines.joinToString("\n").trimEnd().endsWith("\nclass Main") || source.startsWith("class"))
		}
	}

	@Test
	fun `a star import of the package is not enough`() {
		// `A` would still mean a class A of package p, which wins over a star import.
		assertEquals("${nl}import a.A", insert("package p\nimport a.*", "a.A").single().newText)
	}

	@Test
	fun `inserts before the very first import`() {
		val edit =
			insert(
				"""
				package p
				import b.B
				""".trimIndent(),
				"a.A",
			).single()
		assertEquals(1, edit.range.start.line)
		assertEquals(0, edit.range.start.column)
		assertEquals("import a.A$nl", edit.newText)
	}

	@Test
	fun `appends after the last import when it sorts last`() {
		val edit =
			insert(
				"""
				package p
				import a.A
				import b.B
				""".trimIndent(),
				"z.Z",
			).single()
		// Pure insertion at the end of `import b.B` (line 2, col 10).
		assertEquals(edit.range.start, edit.range.end)
		assertEquals(2, edit.range.start.line)
		assertEquals(10, edit.range.start.column)
		assertEquals("${nl}import z.Z", edit.newText)
	}

	@Test
	fun `skips an exact duplicate import`() {
		assertTrue(
			insert(
				"""
				package p
				import a.A
				""".trimIndent(),
				"a.A",
			).isEmpty(),
		)
	}

	@Test
	fun `inserts after the package statement when there are no imports`() {
		val edit =
			insert(
				"""
				package p

				class X
				""".trimIndent(),
				"a.A",
			).single()
		assertEquals(0, edit.range.start.line)
		assertEquals(9, edit.range.start.column)
		assertEquals("${nl}import a.A", edit.newText)
	}

	@Test
	fun `inserts after the annotations of a file that holds nothing else`() {
		val edit = insert("@file:Suppress(\"unused\")", "a.A").single()
		assertEquals(0, edit.range.start.line)
		assertEquals(24, edit.range.start.column)
		assertEquals("${nl}import a.A", edit.newText)
	}
}
