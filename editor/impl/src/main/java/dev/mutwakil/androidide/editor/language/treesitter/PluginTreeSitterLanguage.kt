package dev.mutwakil.androidide.editor.language.treesitter

import android.content.Context
import android.content.res.AssetManager
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSLanguageCache
import dev.mutwakil.androidide.editor.language.newline.TSBracketsHandler
import dev.mutwakil.androidide.editor.language.newline.TSCStyleBracketsHandler
import dev.mutwakil.androidide.editor.schemes.LanguageSpecProvider
import dev.mutwakil.androidide.editor.schemes.LocalCaptureSpecProvider.newLocalCaptureSpec
import dev.mutwakil.androidide.lsp.api.ILanguageServer
import dev.mutwakil.androidide.lsp.api.ILanguageServerRegistry
import io.github.rosemoe.sora.util.MyCharacter
import java.io.File
import java.util.IdentityHashMap

class PluginTreeSitterLanguage(
	langType: String,
	languageSpec: TreeSitterLanguageSpec,
	private val grammar: TSLanguage,
	private val languageServerId: String?,
) : TreeSitterLanguage(langType, languageSpec) {
	private var destroyed = false

	override val languageServer: ILanguageServer?
		get() = languageServerId?.let { ILanguageServerRegistry.default.getServer(it) }

	override fun checkIsCompletionChar(c: Char): Boolean = MyCharacter.isJavaIdentifierPart(c) || c == '.'

	override fun createNewlineHandlers(): Array<TSBracketsHandler> = arrayOf(TSCStyleBracketsHandler(this))

	override fun destroy() {
		if (destroyed) return
		destroyed = true
		super.destroy()
		PluginGrammars.release(grammar)
	}

	class Factory(
		private val langType: String,
		private val grammarLibrary: File,
		private val grammarName: String,
		private val queriesAssets: AssetManager,
		private val queriesDir: String,
		private val languageServerId: String?,
	) : TreeSitterLanguage.Factory<PluginTreeSitterLanguage> {
		override fun create(context: Context): PluginTreeSitterLanguage {
			val grammar = PluginGrammars.acquire(grammarLibrary, grammarName)
			val spec =
				try {
					LanguageSpecProvider.getLanguageSpec(
						queriesAssets,
						queriesDir,
						grammar,
						newLocalCaptureSpec(langType),
					)
				} catch (e: Throwable) {
					PluginGrammars.release(grammar)
					PluginGrammars.free(grammar)
					if (e !is IllegalArgumentException) throw e
					throw GrammarLoadException("Invalid tree-sitter queries for $grammarName in $queriesDir", e)
				}
			spec.spec.onFreed = { PluginGrammars.free(grammar) }
			return PluginTreeSitterLanguage(langType, spec, grammar, languageServerId)
		}
	}

	class GrammarLoadException(
		message: String,
		cause: Throwable? = null,
	) : RuntimeException(message, cause)
}

object PluginGrammars {
	private const val FREE_TIMEOUT_MS = 5_000L

	/** How many open files use each grammar. */
	private val users = IdentityHashMap<TSLanguage, Int>()

	/** The same with the closed files whose last work in the background has not ended yet. */
	private val holders = IdentityHashMap<TSLanguage, Int>()
	private val libraries = IdentityHashMap<TSLanguage, String>()
	private val retired = mutableSetOf<String>()

	// The IDE's own grammars share TSLanguageCache with plugin grammars, keyed by name. A plugin
	// grammar loaded first under one of these names would serve the IDE's editors, and retiring
	// the plugin would close it under them, so these names are refused whatever the load order.
	internal val HOST_GRAMMAR_NAMES = setOf("java", "javascript", "json", "kotlin", "log", "xml")

	@Synchronized
	fun acquire(
		library: File,
		name: String,
	): TSLanguage {
		if (name in HOST_GRAMMAR_NAMES) {
			throw PluginTreeSitterLanguage.GrammarLoadException(
				"tree_sitter_$name is the IDE's own grammar; a plugin grammar cannot reuse its name",
			)
		}
		val path = library.absolutePath
		// Another file can load a grammar of this name while this one waits, so look again after that
		while (true) {
			val cached = TSLanguageCache.get(name) ?: break
			if (isReusable(cached, name, path)) break
			evict(cached, name)
		}
		val grammar =
			try {
				TSLanguage.loadLanguage(path, name)
			} catch (e: IllegalArgumentException) {
				throw PluginTreeSitterLanguage.GrammarLoadException("Invalid tree-sitter grammar name '$name'", e)
			} ?: throw PluginTreeSitterLanguage.GrammarLoadException("Unable to load tree_sitter_$name from $path")
		libraries[grammar] = path
		users.merge(grammar, 1, Int::plus)
		holders.merge(grammar, 1, Int::plus)
		return grammar
	}

	/** Fails if the [cached] grammar can be neither used nor replaced. */
	private fun isReusable(
		cached: TSLanguage,
		name: String,
		path: String,
	): Boolean {
		val owner =
			libraries[cached]
				?: throw PluginTreeSitterLanguage.GrammarLoadException(
					"tree_sitter_$name is already loaded by the IDE; a plugin grammar cannot reuse its name",
				)
		if (owner == path && name !in retired) return true
		if (users.containsKey(cached)) {
			throw PluginTreeSitterLanguage.GrammarLoadException(
				"tree_sitter_$name from $owner is still open in an editor; $path cannot be loaded until it is closed",
			)
		}
		return false
	}

	private fun evict(
		cached: TSLanguage,
		name: String,
	) {
		if (!waitUntilFree(cached)) {
			throw PluginTreeSitterLanguage.GrammarLoadException("tree_sitter_$name is still in use by a file that was closed")
		}
		// The last one that used it closes it if it is retired
		if (cached in libraries) closeGrammar(cached)
	}

	/** Files are opened in the background, so this does not block the main thread. */
	private fun waitUntilFree(grammar: TSLanguage): Boolean {
		val end = System.nanoTime() + FREE_TIMEOUT_MS * 1_000_000
		while (grammar in holders) {
			val left = (end - System.nanoTime()) / 1_000_000
			if (left <= 0) return false
			(this as Object).wait(left)
		}
		return true
	}

	/** A file that used the [grammar] was closed. */
	@Synchronized
	fun release(grammar: TSLanguage) {
		users.computeIfPresent(grammar) { _, count -> (count - 1).takeIf { it > 0 } }
	}

	/** Nothing of a file that used the [grammar] runs any more. */
	@Synchronized
	fun free(grammar: TSLanguage) {
		if (holders.computeIfPresent(grammar) { _, count -> (count - 1).takeIf { it > 0 } } != null) return
		if (grammar.name in retired && grammar in libraries) closeGrammar(grammar)
		(this as Object).notifyAll()
	}

	@Synchronized
	fun retire(name: String) {
		if (holders.keys.any { it.name == name }) {
			retired += name
			return
		}
		TSLanguageCache.get(name)?.takeIf { it in libraries }?.let(::closeGrammar)
	}

	private fun closeGrammar(grammar: TSLanguage) {
		retired.remove(grammar.name)
		libraries.remove(grammar)
		grammar.close()
	}
}
