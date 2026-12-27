package dev.mutwakil.androidide.lsp.xml.providers.completion.layout

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.indexing.InMemoryIndex
import dev.mutwakil.androidide.indexing.jvm.JvmClassInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.util.BackgroundIndexer
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/** Kotlin views are offered from their sources, with no build, and only to the modules that compile them. */
class KotlinSourceLookupTest {
	private val backing = InMemoryIndex(JvmSymbolDescriptor)
	private val index = JvmSymbolIndex(backing, BackgroundIndexer(backing))
	private val lookup = KotlinSourceLookup(index) { listOf(File("/project/app/src/main/java")) }

	private fun declare(
		file: String,
		simpleName: String,
		kind: JvmSymbolKind = JvmSymbolKind.CLASS,
	) = runBlocking {
		index.activateSource(file)
		index.insert(
			JvmSymbol(
				key = "dev/mutwakil/ui/$simpleName",
				sourceId = file,
				name = "dev/mutwakil/ui/$simpleName",
				shortName = simpleName,
				packageName = "dev.mutwakil.ui",
				kind = kind,
				language = JvmSourceLanguage.KOTLIN,
				data = JvmClassInfo(),
			),
		)
	}

	@Test
	fun `the packages and classes of the module's Kotlin files are offered`() {
		declare("/project/app/src/main/java/dev/mutwakil/ui/MyView.kt", "MyView")

		assertThat(lookup.children("").map { it.qualifiedName }).containsExactly("dev")
		assertThat(lookup.children("dev").map { it.qualifiedName }).containsExactly("dev.mutwakil")
		assertThat(lookup.children("dev.mutwakil.ui").map { it.qualifiedName }).containsExactly("dev.mutwakil.ui.MyView")
		assertThat(lookup.isPackage("dev.mutwakil")).isTrue()
		assertThat(lookup.isClass("dev.mutwakil.ui.MyView")).isTrue()
	}

	@Test
	fun `files outside the module's sources are not offered`() {
		declare("/project/other/src/main/java/dev/mutwakil/ui/OtherView.kt", "OtherView")
		declare("/project/app/src/test/java/dev/mutwakil/ui/TestView.kt", "TestView")

		assertThat(lookup.children("")).isEmpty()
		assertThat(lookup.children("dev.mutwakil.ui")).isEmpty()
		assertThat(lookup.isPackage("dev")).isFalse()
	}

	@Test
	fun `what cannot be a view is not offered`() {
		val file = "/project/app/src/main/java/dev/mutwakil/ui/Views.kt"
		declare(file, "Listener", JvmSymbolKind.INTERFACE)
		declare(file, "Registry", JvmSymbolKind.OBJECT)
		declare(file, "ViewsKt", JvmSymbolKind.FILE_FACADE)

		assertThat(lookup.children("dev.mutwakil.ui")).isEmpty()
	}
}
