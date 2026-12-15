package dev.mutwakil.androidide.lsp.kotlin.compiler

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.indexing.InMemoryIndex
import dev.mutwakil.androidide.indexing.jvm.JVM_LIBRARY_SYMBOL_INDEX
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.service.IndexRegistry
import dev.mutwakil.androidide.indexing.util.BackgroundIndexer
import org.junit.Test

class KotlinProjectModelIndexTest {
	@Test
	fun `index getters read the bound registry, not the global manager`() {
		val registry = IndexRegistry()
		val backing = InMemoryIndex(JvmSymbolDescriptor)
		val library = JvmSymbolIndex(backing, BackgroundIndexer(backing))
		registry.register(JVM_LIBRARY_SYMBOL_INDEX, library)

		val libraryIndex = runCatching { newModel(registry).libraryIndex }

		assertThat(libraryIndex.getOrNull()).isSameInstanceAs(library)
	}

	private fun newModel(registry: IndexRegistry) = KotlinProjectModel(registry)
}
