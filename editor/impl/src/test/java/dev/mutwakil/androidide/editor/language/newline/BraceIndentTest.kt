package dev.mutwakil.androidide.editor.language.newline

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BraceIndentTest {
	/** Indentation of the line that Enter at the `|` would start. */
	private fun newLineIndent(
		source: String,
		tabSize: Int = 4,
	): Int {
		val cursor = source.indexOf('|')
		val lines = source.removeRange(cursor, cursor + 1).split('\n')
		val line = source.substring(0, cursor).count { it == '\n' }
		val column = cursor - (source.lastIndexOf('\n', cursor) + 1)
		val before = lines[line].substring(0, column).takeWhile { it.isWhitespace() }
		val current = before.sumOf { if (it == '\t') tabSize else 1 }
		return current + BraceIndent.advance({ lines[it] }, line, column, tabSize)
	}

	@Test
	fun `a statement before a closing brace keeps its indentation`() {
		assertThat(newLineIndent("class A {\n    void a() {\n        int x = 1;|\n    }\n}")).isEqualTo(8)
	}

	@Test
	fun `an opening bracket indents, also on the last line`() {
		assertThat(newLineIndent("class A {\n    fun a() {|")).isEqualTo(8)
		assertThat(newLineIndent("foo(|")).isEqualTo(4)
	}

	@Test
	fun `the unit of the file wins over the tab size`() {
		assertThat(newLineIndent("class A {\n  fun a() {|")).isEqualTo(4)
	}

	@Test
	fun `brackets in comments and literals do not count`() {
		assertThat(newLineIndent("    val a = \"{\" // (|")).isEqualTo(4)
		assertThat(newLineIndent("    val c = '{' /* [ */|")).isEqualTo(4)
	}

	@Test
	fun `a lambda arrow and a trailing assignment indent`() {
		assertThat(newLineIndent("    list.forEach { item ->|")).isEqualTo(8)
		assertThat(newLineIndent("    val a =|")).isEqualTo(8)
	}

	@Test
	fun `closing a multi line call returns to the line that opened it`() {
		assertThat(newLineIndent("    foo(a,\n            b)|")).isEqualTo(4)
	}

	@Test
	fun `a braceless block indents its single statement only`() {
		assertThat(newLineIndent("    if (a)|")).isEqualTo(8)
		assertThat(newLineIndent("    if (a)\n        b();|")).isEqualTo(4)
		assertThat(newLineIndent("    if (a) b()|")).isEqualTo(4)
		assertThat(newLineIndent("    } else if (f(a))|")).isEqualTo(8)
	}

	@Test
	fun `the end of a call chain returns to its start`() {
		assertThat(newLineIndent("    builder\n            .a()\n            .b();|")).isEqualTo(4)
	}

	@Test
	fun `a block comment aligns its stars`() {
		assertThat(newLineIndent("    /**|")).isEqualTo(5)
		assertThat(newLineIndent("    /**\n     * a {|")).isEqualTo(5)
	}

	@Test
	fun `a condition spread over lines indents its body`() {
		assertThat(newLineIndent("    if (ready &&\n        enabled)|")).isEqualTo(8)
		assertThat(newLineIndent("    if (ready &&\n        enabled)\n        go();|")).isEqualTo(4)
		assertThat(newLineIndent("    if (ready &&\n        enabled) return;|")).isEqualTo(4)
	}

	@Test
	fun `the spaces inside a multiline string or comment are not the unit`() {
		assertThat(newLineIndent("val a = \"\"\"\n  text\n\"\"\"\nclass A {\n    fun f() {|}\n}")).isEqualTo(8)
		assertThat(newLineIndent("/*\n  text\n*/\nclass A {\n    fun f() {|")).isEqualTo(8)
	}
}
