package dev.mutwakil.androidide.ui.outline

import dev.mutwakil.androidide.editor.language.outline.OutlineSymbol
import dev.mutwakil.androidide.editor.language.outline.OutlineSymbolKind
import dev.mutwakil.androidide.models.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineRowsTest {
	private val outline = listOf(
		symbol("Outer", symbol("Nested", symbol("leaf")), symbol("Nested", symbol("other"))),
		symbol("Sibling"),
	)

	@Test
	fun `walks symbols in display order with indentation and leaves marked correctly`() {
		val rows = flattenOutline(outline, emptySet())

		assertEquals(listOf("Outer", "Nested", "leaf", "Nested", "other", "Sibling"), rows.map { it.symbol.name })
		assertEquals(listOf(0, 1, 2, 1, 2, 0), rows.map { it.depth })
		assertEquals(listOf(true, true, false, true, false, false), rows.map { it.hasChildren })
		assertTrue(rows.none { it.collapsed })
		assertEquals(rows.size, rows.map { it.path }.toSet().size)
	}

	@Test
	fun `collapsing one branch does not hide descendants of an identically named sibling`() {
		val expanded = flattenOutline(outline, emptySet())
		val firstNested = expanded.first { it.symbol.name == "Nested" }
		val collapsed = flattenOutline(outline, setOf(firstNested.path))

		assertEquals(listOf("Outer", "Nested", "Nested", "other", "Sibling"), collapsed.map { it.symbol.name })
		assertTrue(collapsed.single { it.path == firstNested.path }.collapsed)
		assertFalse(collapsed.first { it.symbol.name == "other" }.collapsed)
		assertEquals(expanded.first { it.symbol.name == "other" }.path, collapsed.first { it.symbol.name == "other" }.path)
	}

	private fun symbol(name: String, vararg children: OutlineSymbol) =
		OutlineSymbol(name, null, OutlineSymbolKind.ELEMENT, Range.NONE, Range.NONE, children.toList())
}
