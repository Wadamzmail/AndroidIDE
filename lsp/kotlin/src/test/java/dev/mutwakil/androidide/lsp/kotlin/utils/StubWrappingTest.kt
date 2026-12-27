package dev.mutwakil.androidide.lsp.kotlin.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StubWrappingTest {
	private val parameters = "firstParameter: String, secondParameter: Int, thirdParameter: Boolean"
	private val arguments = "firstParameter, secondParameter, thirdParameter"

	@Test
	fun `keeps a stub that already fits`() {
		val stub = "override fun a() {\n\t\tsuper.a()\n\t}"
		assertEquals(stub, wrapLongStub(stub, "\t", "\t"))
	}

	@Test
	fun `wraps a long signature with the file's indentation`() {
		val stub = "\toverride fun aRatherLongFunctionName($parameters) {\n\t\tTODO()\n\t}"
		val wrapped = wrapLongStub(stub, "\t", "\t")
		assertTrue(wrapped, wrapped.startsWith("\toverride fun aRatherLongFunctionName(\n\t\tfirstParameter: String,\n"))
		assertTrue(wrapped, wrapped.endsWith("\n\t) {\n\t\tTODO()\n\t}"))
	}

	@Test
	fun `counts the destination indentation in the line width`() {
		val indent = "        "
		// 95 columns: fits inside the four-space wrapper, not after eight spaces.
		val stub = "${indent}override fun f(${"a".repeat(64)}: Int, b: Int) {\n$indent    TODO()\n$indent}"
		val wrapped = wrapLongStub(stub, indent, "    ")
		assertTrue(wrapped, wrapped.lines().all { it.length <= 100 })
	}

	@Test
	fun `keeps the typed prefix out and the tab stop in place`() {
		val mark = "/*stop*/"
		val stub = "aRatherLongFunctionName($parameters) {\n  return super.aRatherLongFunctionName($arguments)$mark\n}"
		val wrapped = wrapLongStub(stub, "", "  ", "override fun ", mark)
		assertTrue(wrapped, wrapped.startsWith("aRatherLongFunctionName(\n  firstParameter: String,\n"))
		assertTrue(wrapped, wrapped.contains(")$mark\n}"))
	}

	@Test
	fun `returns text it cannot parse unchanged`() {
		val stub = "override fun broken(" + "x".repeat(120)
		assertEquals(stub, wrapLongStub(stub, "", "\t"))
	}
}
