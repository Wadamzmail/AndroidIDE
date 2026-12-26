package dev.mutwakil.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.models.DiagnosticResult
import org.junit.Test
import java.nio.file.Paths
import java.time.Instant

class DiagnosticCacheTest {
	private val file = Paths.get("A.java")
	private val cache = DiagnosticCache()

	private fun put(
		generation: Int,
		startedAt: Instant = Instant.now(),
	) = DiagnosticResult(file, ArrayList()).also { cache.put(file, it, generation, startedAt) }

	@Test
	fun `a result is used until its file changes`() {
		val result = put(cache.generation)
		assertThat(cache.get(file, Instant.EPOCH)).isSameInstanceAs(result)
		assertThat(cache.get(file, Instant.now().plusSeconds(1))).isNull()
		cache.forget(file)
		assertThat(cache.get(file, Instant.EPOCH)).isNull()
	}

	@Test
	fun `a file edited during its analysis is analyzed again`() {
		val startedAt = Instant.now()
		put(cache.generation, startedAt)
		assertThat(cache.get(file, startedAt.plusNanos(1))).isNull()
	}

	@Test
	fun `an analysis that was running during an invalidation is not kept`() {
		val generation = cache.generation
		cache.invalidate()
		put(generation)
		assertThat(cache.get(file, Instant.EPOCH)).isNull()
		assertThat(cache.latest).isSameInstanceAs(DiagnosticResult.NO_UPDATE)
	}
}
