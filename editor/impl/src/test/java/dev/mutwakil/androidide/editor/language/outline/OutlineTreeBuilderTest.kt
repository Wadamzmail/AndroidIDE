package dev.mutwakil.androidide.editor.language.outline

import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineTreeBuilderTest {
	@Test
	fun `sorts by source order and assigns children to the nearest enclosing declaration`() {
		val outer = raw("Outer", 0, 90, OutlineSymbolKind.CLASS)
		val inner = raw("Inner", 0, 50, OutlineSymbolKind.CLASS)
		val method = raw("run", 10, 20, OutlineSymbolKind.METHOD, "(value: Int)")
		val field = raw("count", 60, 70, OutlineSymbolKind.FIELD)
		val next = raw("Next", 95, 120, OutlineSymbolKind.CLASS)

		val roots = OutlineTreeBuilder.build(listOf(next, method, field, inner, outer))

		assertEquals(listOf("Outer", "Next"), roots.map { it.name })
		assertEquals(listOf("Inner", "count"), roots.first().children.map { it.name })
		val nestedMethod = roots.first().children.first().children.single()
		assertEquals("run", nestedMethod.name)
		assertEquals(OutlineSymbolKind.METHOD, nestedMethod.kind)
		assertEquals("(value: Int)", nestedMethod.detail)
		assertEquals(10, nestedMethod.range.start.index)
		assertEquals(20, nestedMethod.range.end.index)
		assertEquals(11, nestedMethod.selectionRange.start.index)
		assertEquals(14, nestedMethod.selectionRange.end.index)
		assertTrue(nestedMethod.children.isEmpty())
	}

	@Test
	fun `equal and partially overlapping ranges cannot make one symbol a child of another`() {
		val container = raw("Container", 0, 100, OutlineSymbolKind.CLASS)
		val first = raw("first", 10, 30, OutlineSymbolKind.FIELD)
		val sameRange = raw("second", 10, 30, OutlineSymbolKind.FIELD)
		val overlap = raw("overlap", 20, 40, OutlineSymbolKind.FIELD)

		val children = OutlineTreeBuilder.build(listOf(first, sameRange, overlap, container)).single().children

		assertEquals(listOf("first", "second", "overlap"), children.map { it.name })
		assertTrue(children.all { it.children.isEmpty() })
	}

	@Test
	fun `handles empty outlines and maps grammar capture names`() {
		assertTrue(OutlineTreeBuilder.build(emptyList()).isEmpty())
		assertEquals(OutlineSymbolKind.ENUM_MEMBER, OutlineSymbolKind.fromCaptureSuffix("enumMember"))
		assertEquals(OutlineSymbolKind.TYPE_ALIAS, OutlineSymbolKind.fromCaptureSuffix("typeAlias"))
		assertEquals(OutlineSymbolKind.ELEMENT, OutlineSymbolKind.fromCaptureSuffix("element"))
		assertNull(OutlineSymbolKind.fromCaptureSuffix("unknownKind"))
	}

	private fun raw(
		name: String,
		start: Int,
		end: Int,
		kind: OutlineSymbolKind,
		detail: String? = null,
	) = RawOutlineSymbol(name, detail, kind, range(start, end), range(start + 1, start + 1 + name.length))

	private fun range(start: Int, end: Int) = Range(Position(0, start, start), Position(0, end, end))
}
