package dev.mutwakil.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import io.github.rosemoe.sora.editor.ts.TsLanguageSpec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

class TreeSitterLanguageSpecTest {
	private val tsSpec = mockk<TsLanguageSpec>(relaxed = true) { every { language } returns mockk(relaxed = true) }
	private val spec = TreeSitterLanguageSpec(tsSpec)

	@Test
	fun `a shared spec is closed by its last user`() {
		assertThat(spec.share()).isTrue()

		spec.close()
		verify(exactly = 0) { tsSpec.close() }

		spec.close()
		verify(exactly = 1) { tsSpec.close() }
	}

	@Test
	fun `a closed spec cannot be shared`() {
		spec.close()

		assertThat(spec.share()).isFalse()
	}
}
