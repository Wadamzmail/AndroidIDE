package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryError
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TsLanguageSpecTest {
	private val query =
		mockk<TSQuery>(relaxed = true) {
			every { canAccess() } returns true
			every { errorType } returns TSQueryError.None
		}
	private var freed = 0

	@Before
	fun createQueries() {
		mockkStatic(TSQuery::class)
		every { TSQuery.create(any(), any<String>()) } returns query
	}

	@After
	fun restore() = unmockkStatic(TSQuery::class)

	private fun spec() = TsLanguageSpec(mockk(relaxed = true), "(a) @b").apply { onFreed = { freed++ } }

	@Test
	fun `what still runs keeps a closed spec alive`() {
		val spec = spec()
		assertThat(spec.acquire()).isTrue()

		spec.close()
		assertThat(spec.closed).isTrue()
		assertThat(freed).isEqualTo(0)
		verify(exactly = 0) { query.close() }

		spec.release()
		assertThat(freed).isEqualTo(1)
		verify { query.close() }
	}

	@Test
	fun `a spec is freed once, and then nothing can use it`() {
		val spec = spec()
		spec.close()
		spec.close()

		assertThat(freed).isEqualTo(1)
		assertThat(spec.acquire()).isFalse()
	}
}
