package dev.mutwakil.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSLanguageCache
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

class PluginGrammarsTest {
	private val old = grammar()
	private val new = grammar()
	private var cached: TSLanguage? = null

	private fun grammar(): TSLanguage =
		mockk(relaxed = true) {
			every { name } returns NAME
			every { close() } answers { cached = null }
		}

	@Before
	fun loadGrammars() {
		mockkStatic(TSLanguage::class, TSLanguageCache::class)
		every { TSLanguageCache.get(NAME) } answers { cached }
		every { TSLanguage.loadLanguage(any<String>(), NAME) } answers {
			cached ?: (if (firstArg<String>() == OLD.absolutePath) old else new).also { cached = it }
		}
	}

	@After
	fun closeGrammars() {
		PluginGrammars.retire(NAME)
		unmockkStatic(TSLanguage::class, TSLanguageCache::class)
	}

	private fun close(grammar: TSLanguage) {
		PluginGrammars.release(grammar)
		PluginGrammars.free(grammar)
	}

	@Test
	fun `closing one file keeps the grammar for the others`() {
		PluginGrammars.acquire(OLD, NAME)
		PluginGrammars.acquire(OLD, NAME)
		PluginGrammars.retire(NAME)

		close(old)
		verify(exactly = 0) { old.close() }

		close(old)
		verify(exactly = 1) { old.close() }
	}

	@Test
	fun `an updated grammar waits for the last work with the old one`() {
		PluginGrammars.acquire(OLD, NAME)
		PluginGrammars.retire(NAME)
		PluginGrammars.release(old)
		verify(exactly = 0) { old.close() }

		val opening = freeingOld { Opening(NEW) }

		assertThat(opening.result().getOrThrow()).isSameInstanceAs(new)
		verify(exactly = 1) { old.close() }
		close(new)
	}

	@Test
	fun `of two plugins that wait for the same name only one gets it`() {
		PluginGrammars.acquire(OLD, NAME)
		PluginGrammars.release(old)

		val openings = freeingOld { listOf(Opening(NEW), Opening(OTHER)) }
		val results = openings.map { it.result() }

		assertThat(results.count { it.isSuccess }).isEqualTo(1)
		assertThat(results.firstNotNullOf { it.exceptionOrNull() })
			.isInstanceOf(PluginTreeSitterLanguage.GrammarLoadException::class.java)
		close(new)
	}

	/** Frees the old grammar after [open], also if that fails. Else what waits for it would outlive the test. */
	private fun <T> freeingOld(open: () -> T): T =
		try {
			open()
		} finally {
			PluginGrammars.free(old)
		}

	/** Opens a file whose grammar is in [library] on another thread, which waits for the grammar in use. */
	private class Opening(
		library: File,
	) {
		private var result: Result<TSLanguage>? = null
		private val thread = thread { result = runCatching { PluginGrammars.acquire(library, NAME) } }

		init {
			val end = System.nanoTime() + 3_000_000_000
			while (thread.state != Thread.State.TIMED_WAITING) {
				check(thread.isAlive && System.nanoTime() < end) { "It does not wait: $result" }
				Thread.sleep(1)
			}
		}

		fun result(): Result<TSLanguage> {
			thread.join(10_000)
			return checkNotNull(result) { "It still waits" }
		}
	}

	@Test
	fun `a grammar cannot replace one that is open in an editor`() {
		PluginGrammars.acquire(OLD, NAME)

		assertThrows(PluginTreeSitterLanguage.GrammarLoadException::class.java) { PluginGrammars.acquire(NEW, NAME) }
		close(old)
	}

	private companion object {
		const val NAME = "sample"
		val OLD = File("/plugins/old/libtree-sitter-sample.so")
		val NEW = File("/plugins/new/libtree-sitter-sample.so")
		val OTHER = File("/plugins/other/libtree-sitter-sample.so")
	}
}
