package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LocalsKindsTest {
	@Test
	fun `a definition and a reference with the same last word have a kind`() {
		val kinds =
			LocalsKinds.of(
				definitions = mapOf(1 to "definition.var", 2 to "definition.member.method", 3 to "definition.scope.type"),
				references = mapOf(4 to "reference", 5 to "reference.method", 6 to "reference.type"),
			)

		assertThat(kinds).containsExactly(2, "method", 5, "method", 3, "type", 6, "type")
	}

	@Test
	fun `a language with plain references has no kinds`() {
		assertThat(LocalsKinds.of(mapOf(1 to "definition.method"), mapOf(2 to "reference"))).isEmpty()
		assertThat(LocalsKinds.of(mapOf(1 to "local.definition"), mapOf(2 to "local.reference"))).isEmpty()
	}

	@Test
	fun `a reference to nothing that is defined has no kind`() {
		assertThat(LocalsKinds.of(mapOf(1 to "definition.var"), mapOf(2 to "reference.type"))).isEmpty()
	}
}
