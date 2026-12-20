package dev.mutwakil.androidide.lsp.kotlin.completion

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import dev.mutwakil.androidide.indexing.InMemoryIndex
import dev.mutwakil.androidide.indexing.jvm.JvmFunctionInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolDescriptor
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolIndex
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.KotlinFunctionInfo
import dev.mutwakil.androidide.indexing.util.BackgroundIndexer
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Verifies the receiver-scoped index lookup used by [collectUnimportedExtensionMatches].
 *
 * Receiver filtering must happen in the index query, not after collecting every extension with
 * the requested name: otherwise member completion for one receiver leaks unrelated extensions.
 */
@RunWith(JUnit4::class)
class UnimportedExtensionCandidatesTest {
	private fun newIndex(): JvmSymbolIndex {
		val backing = InMemoryIndex(JvmSymbolDescriptor)
		return object : JvmSymbolIndex(backing, BackgroundIndexer(backing)) {
			override fun visibleSourceIds(): Collection<String>? = null
		}
	}

	private fun extensionFunction(
		name: String,
		receiverTypeName: String,
		signature: String = "()",
	): JvmSymbol {
		val receiverFqName = receiverTypeName.replace('/', '.')
		return JvmSymbol(
			key = "$name@$receiverFqName$signature",
			sourceId = "stdlib.jar",
			name = "com.example.$name",
			shortName = name,
			packageName = "com.example",
			kind = JvmSymbolKind.EXTENSION_FUNCTION,
			language = JvmSourceLanguage.KOTLIN,
			data = JvmFunctionInfo(
				kotlin = KotlinFunctionInfo(
					receiverTypeName = receiverTypeName,
					receiverTypeDisplayName = receiverFqName,
				),
			),
		)
	}

	private fun JvmSymbolIndex.insertBlocking(symbol: JvmSymbol) = runBlocking { insert(symbol) }

	@Test
	fun `receiver lookup only returns extensions declared for that receiver type`() {
		val index = newIndex()
		index.insertBlocking(extensionFunction("getName", "kotlin/String"))
		index.insertBlocking(extensionFunction("getName", "kotlin/Int"))
		index.insertBlocking(extensionFunction("getName", "android/content/Context"))

		val stringExtensions = index.findExtensionsFor("kotlin/String", "getName").toList()

		assertThat(stringExtensions.map { it.receiverTypeFqName })
			.containsExactly("kotlin.String")
		assertThat(stringExtensions.map { it.shortName }).containsExactly("getName")
	}

	@Test
	fun `receiver lookup keeps overloads for the same receiver`() {
		val index = newIndex()
		index.insertBlocking(extensionFunction("getName", "kotlin/String"))
		index.insertBlocking(extensionFunction("getName", "kotlin/String", "(kotlin.Int)"))
		index.insertBlocking(extensionFunction("getName", "kotlin/Int"))

		val stringExtensions = index.findExtensionsFor("kotlin/String").toList()

		assertThat(stringExtensions.map { it.shortName }).containsExactly("getName", "getName")
		assertThat(stringExtensions.map { it.key }).hasSize(2)
	}

	@Test
	fun `receiver lookup supports a supertype query without including unrelated receiver types`() {
		val index = newIndex()
		index.insertBlocking(extensionFunction("describe", "kotlin/Any"))
		index.insertBlocking(extensionFunction("describe", "kotlin/String"))
		index.insertBlocking(extensionFunction("describe", "kotlin/Int"))

		// The collector queries the concrete receiver and each of its supertypes independently.
		val stringAndSupertypeExtensions =
			(index.findExtensionsFor("kotlin.String") + index.findExtensionsFor("kotlin/Any")).toList()

		assertThat(stringAndSupertypeExtensions.map { it.receiverTypeFqName })
			.containsExactly("kotlin.String", "kotlin.Any")
	}
}
