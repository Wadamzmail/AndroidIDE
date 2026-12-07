package dev.mutwakil.androidide.lsp.kotlin.compiler.services

import io.mockk.mockk
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SourceModuleLookupMemoTest {
	@Test
	fun `memoizes both successful lookups and misses using the source id`() {
		val memo = SourceModuleLookupMemo(capacity = 2)
		val module = mockk<KaModule>()

		assertSame(module, memo.lookup("known") { id ->
			assertEquals("known", id)
			module
		})
		assertNull(memo.lookup("unknown") { null })
		assertSame(module, memo.lookup("known") { error("cache hit recomputed") })
		assertNull(memo.lookup("unknown") { error("cached miss recomputed") })
	}

	@Test
	fun `reading a cached miss promotes it and evicts the least recently used hit`() {
		val memo = SourceModuleLookupMemo(capacity = 2)
		val original = mockk<KaModule>()
		val replacement = mockk<KaModule>()

		memo.lookup("missing") { null }
		memo.lookup("first") { original }
		assertNull(memo.lookup("missing") { error("cached miss recomputed") })
		memo.lookup("second") { original }

		assertEquals(2, memo.size)
		assertNull(memo.lookup("missing") { error("recently accessed miss was evicted") })
		assertSame(replacement, memo.lookup("first") { replacement })
	}

	@Test
	fun `a failed lookup can be attempted again`() {
		val memo = SourceModuleLookupMemo(capacity = 1)
		val expected = mockk<KaModule>()

		assertThrows(IllegalStateException::class.java) { memo.lookup("source") { error("lookup failed") } }
		assertSame(expected, memo.lookup("source") { expected })
	}
}
