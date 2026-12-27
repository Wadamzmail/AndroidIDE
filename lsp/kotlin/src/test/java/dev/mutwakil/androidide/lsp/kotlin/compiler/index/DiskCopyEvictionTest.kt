package dev.mutwakil.androidide.lsp.kotlin.compiler.index

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.kotlin.compiler.isQueuedOnLock
import dev.mutwakil.androidide.lsp.kotlin.compiler.read
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.utils.toVirtualFileOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.junit.Test
import java.lang.ref.Reference
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.io.path.writeText

@OptIn(ResolutionSideKtFileAccess::class)
internal class DiskCopyEvictionTest : KtLspTest() {
	private fun diskText(path: Path): String = env.project.read { env.ktSymbolIndex.getKtFile(path)!!.text }

	@Test
	fun evictingTheDiskCopyServesTheRewrittenText() {
		createSourceFile("Foo.kt", "fun oldName() = 1")
		val path = env.sourceRoots.first().resolve("Foo.kt")
		assertThat(diskText(path)).contains("oldName")

		path.writeText("fun renamedFunction(): Int = 2")
		assertThat(diskText(path)).contains("oldName")

		env.ktSymbolIndex.evictDiskCopy(path)
		assertThat(diskText(path)).contains("renamedFunction")
	}

	@Test
	fun indexingAFileRewrittenOnDiskIndexesTheNewText() {
		createSourceFile("Used.kt", "package p\n\nfun first(a: Int): Int = a\n")
		val user = createSourceFile("User.kt", "package p\n\nfun user(): Int = first(1)\n")
		val path = env.sourceRoots.first().resolve("Used.kt")
		// Resolving User.kt builds Used.kt's FIR from its stubs, without its tree, as for any closed file in use.
		analyzeMaybeDanglingForTest(user) { user.collectDescendantsOfType<KtCallExpression>().single().resolveToCall() }
		// No event follows, as when a build rewrites a generated source.
		path.writeText("package p\n\nfun first(a: Int): Int = a\nfun second(): Int = 2\n")

		index(path)

		assertThat(
			env.ktSymbolIndex.sourceIndex
				.findByPrefix("")
				.map { it.shortName }
				.toList(),
		).containsExactly("first", "second")
	}

	@Test
	fun aCopyLoadedOutsideKtSymbolIndexIsReloadedOnceTheFileChanges() {
		createSourceFile("Used.kt", "package p\n\nfun first(a: Int): Int = a\n")
		val path = env.sourceRoots.first().resolve("Used.kt")
		// As onFileChangedOnDisk does: drop the copy, then load a new one through PsiManager, not KtSymbolIndex.
		env.ktSymbolIndex.evictDiskCopy(path)
		val copy = env.ktFile(path)
		// Loads the copy's tree from this text.
		assertThat(env.project.read { copy.declarations.map { it.name } }).containsExactly("first")
		path.writeText("package p\n\nfun first(a: Int): Int = a\nfun second(): Int = 2\n")

		index(path)
		assertThat(
			env.ktSymbolIndex.sourceIndex
				.findByPrefix("")
				.map { it.shortName }
				.toList(),
		).containsExactly("first", "second")
		// PsiManager holds a disk copy weakly. FIR holds the copies it was told about, as this does.
		Reference.reachabilityFence(copy)
	}

	@Test(timeout = 60_000)
	fun aReaderRacingTheReloadDoesNotKeepTheFileOutOfTheIndex() {
		createSourceFile("Used.kt", "package p\n\nfun first(a: Int): Int = a\n")
		val path = env.sourceRoots.first().resolve("Used.kt")
		val vf = checkNotNull(path.toVirtualFileOrNull())
		assertThat(diskText(path)).doesNotContain("second")
		path.writeText("package p\n\nfun first(a: Int): Int = a\nfun second(): Int = 2\n")

		lateinit var reload: Thread
		env.project.read {
			reload = thread { env.ktSymbolIndex.diskCopyForIndexing(vf) }
			// The reload has seen the change and now waits for the write lock behind this reader.
			while (!env.project.isQueuedOnLock(reload)) {
				check(reload.isAlive) { "the reload finished without waiting for the write lock" }
				Thread.onSpinWait()
			}
			env.ktSymbolIndex.getKtFile(path)
		}
		reload.join()

		index(path)
		assertThat(
			env.ktSymbolIndex.sourceIndex
				.findByPrefix("")
				.map { it.shortName }
				.toList(),
		).containsExactly("first", "second")
	}

	@Test
	fun aCallerSeesASignatureRewrittenOnDiskOnceTheFileIsIndexed() {
		createSourceFile("Used.kt", "package p\n\nfun first(a: Int): Int = a\n")
		val user = createSourceFile("User.kt", "package p\n\nfun user(): Int = first(1)\n")
		val path = env.sourceRoots.first().resolve("Used.kt")
		// Builds Used.kt's FIR from its old text.
		assertThat(diagnosticsOf(user)).isEmpty()
		path.writeText("package p\n\nfun first(a: String): Int = a.length\n")

		index(path)

		assertThat(diagnosticsOf(user)).containsExactly("ARGUMENT_TYPE_MISMATCH")
	}

	private fun diagnosticsOf(file: KtFile): List<String> =
		analyzeMaybeDanglingForTest(file) {
			file.collectDiagnostics(KaDiagnosticCheckerFilter.EXTENDED_AND_COMMON_CHECKERS).map { it.factoryName }
		}

	/** Runs one index pass over [path]. A declaration FIR has no match for is left out of the index. */
	private fun index(path: Path) =
		runBlocking {
			val worker = env.ktSymbolIndex.indexWorker
			worker.submitCommand(IndexCommand.IndexSourceFile(checkNotNull(path.toVirtualFileOrNull())))
			worker.submitCommand(IndexCommand.Stop)
			withTimeout(20_000) { worker.start() }
		}
}
