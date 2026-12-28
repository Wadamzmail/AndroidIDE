package dev.mutwakil.androidide.lsp.kotlin.stubs

import dev.mutwakil.androidide.lsp.kotlin.compiler.AbstractCompilationEnvironment
import dev.mutwakil.androidide.lsp.kotlin.compiler.index.KtSymbolIndex
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPreemptedException
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.AnalysisPriority
import dev.mutwakil.androidide.lsp.kotlin.compiler.modules.ScheduledCancelChecker
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.FileManager
import dev.mutwakil.androidide.tasks.createJobCancelChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.asJava.KotlinAsJavaSupport
import org.jetbrains.kotlin.com.intellij.psi.PsiClass
import org.jetbrains.kotlin.fileClasses.JvmFileClassUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest

/** The outcome of generating Java stubs for one saved Kotlin file. */
sealed interface KotlinJavaStubResult {
	/**
	 * Stubs for the source whose bytes hash to [sourceHash].
	 *
	 * @property stubs Java source by path relative to the stub root, `/`-separated. Empty when Java
	 *   can see nothing in the file, which is a result: earlier stubs of the file must go.
	 * @property hasUnresolvedTypes A signature names a type that did not resolve, such as a class only
	 *   a build generates, so the file is worth generating again even though it has not changed.
	 */
	data class Generated(
		val sourceHash: String,
		val stubs: Map<String, String>,
		val hasUnresolvedTypes: Boolean,
	) : KotlinJavaStubResult

	/** The file could not be analyzed as saved. Keep its stubs; asking again may succeed if [canRetry]. */
	data class Unavailable(
		val reason: String,
		val canRetry: Boolean,
	) : KotlinJavaStubResult
}

/**
 * Generates Java source stubs from the light classes of a saved Kotlin file.
 *
 * Light classes are the Kotlin compiler's own Java view of Kotlin, the same one IntelliJ shows to
 * Java code, so no JVM lowering is reimplemented here.
 */
internal object KotlinJavaStubGenerator {
	private const val UTF8_BOM = "\uFEFF"

	/** Not worth retrying: an open file is generated again when it is saved. */
	private val PSI_NOT_SAVED_TEXT = KotlinJavaStubResult.Unavailable("its PSI is not the saved text", canRetry = false)

	private val PSI_OUTDATED = KotlinJavaStubResult.Unavailable("its PSI is outdated", canRetry = true)

	/** Increase whenever the same source would now render differently, so stored stubs regenerate. */
	const val VERSION = 2

	/**
	 * Generates the stubs of [path] at the lowest analysis priority.
	 *
	 * The result describes the bytes on disk: while an editor holds unsaved changes it is
	 * [KotlinJavaStubResult.Unavailable] rather than stubs for text nobody saved. A closed file that
	 * something else wrote, such as git or the terminal, is reloaded first.
	 */
	suspend fun generate(
		environment: AbstractCompilationEnvironment,
		path: Path,
	): KotlinJavaStubResult {
		val index = environment.ktSymbolIndex
		if (!index.awaitSourceScan()) {
			return KotlinJavaStubResult.Unavailable("the project's sources are still being scanned", canRetry = true)
		}
		val bytes =
			try {
				withContext(Dispatchers.IO) { Files.readAllBytes(path) }
			} catch (_: NoSuchFileException) {
				return KotlinJavaStubResult.Unavailable("the file does not exist", canRetry = false)
			}

		val attempt = analyze(index, path, bytes)
		if (attempt != PSI_NOT_SAVED_TEXT || FileManager.isActive(path)) return attempt
		environment.onFileChangedOnDisk(path)
		val reloaded = analyze(index, path, bytes)
		// It changed again meanwhile, and no save will follow for a closed file.
		return if (reloaded == PSI_NOT_SAVED_TEXT) PSI_OUTDATED else reloaded
	}

	private suspend fun analyze(
		index: KtSymbolIndex,
		path: Path,
		bytes: ByteArray,
	): KotlinJavaStubResult {
		val delegate = createJobCancelChecker()
		return try {
			index.withLiveKtFileAsync(path) { live ->
				// Reloading a file does not replace the PSI another request, such as find usages, has pinned.
				if (!live.read(KtFile::isValid)) return@withLiveKtFileAsync PSI_OUTDATED
				val checker = ScheduledCancelChecker(delegate)
				live.analyzing(AnalysisPriority.INDEXING, checker) { ktFile ->
					if (live.isStale || !matches(ktFile.text, bytes)) {
						PSI_NOT_SAVED_TEXT
					} else {
						render(ktFile, sha256(bytes), checker)
					}
				}
			} ?: KotlinJavaStubResult.Unavailable("it has no Kotlin PSI", canRetry = true)
		} catch (_: AnalysisPreemptedException) {
			// Not retried here: the caller's queue has other work to do while the editor is busy.
			KotlinJavaStubResult.Unavailable("the analysis was preempted", canRetry = true)
		}
	}

	private fun render(
		file: KtFile,
		sourceHash: String,
		checker: ICancelChecker,
	): KotlinJavaStubResult.Generated {
		val packageName = file.packageFqName.asString()
		val stubs = LinkedHashMap<String, String>()
		var hasUnresolvedTypes = false

		for (cls in lightClasses(file)) {
			checker.abortIfCancelled()
			val name = cls.name?.takeIf(::isJavaIdentifier) ?: continue
			val renderer = JavaStubRenderer(checker::abortIfCancelled)
			val relativePath = (packageName.split('.').filter(String::isNotEmpty) + "$name.java").joinToString("/")
			stubs[relativePath] = renderer.render(cls, packageName)
			hasUnresolvedTypes = hasUnresolvedTypes || renderer.hasUnresolvedTypes
		}
		checker.abortIfCancelled()
		return KotlinJavaStubResult.Generated(sourceHash, stubs, hasUnresolvedTypes)
	}

	/** The classes Java sees in [file]. Call it in an analysis session of the file. */
	internal fun lightClasses(file: KtFile): Sequence<PsiClass> {
		val support = KotlinAsJavaSupport.getInstance(file.project)
		val classes =
			file.declarations
				.asSequence()
				.filterIsInstance<KtClassOrObject>()
				.filterNot { it.hasModifier(KtTokens.PRIVATE_KEYWORD) }
				.mapNotNull(support::getLightClass)
		return classes + listOfNotNull(facade(file, support))
	}

	private fun facade(
		file: KtFile,
		support: KotlinAsJavaSupport,
	): PsiClass? =
		when {
			!file.hasTopLevelCallables() -> null

			// Several files share a multifile facade, so its stub must hold the members of all of them.
			JvmFileClassUtil.getFileClassInfoNoResolve(file).withJvmMultifileClass -> support.getLightFacade(file)

			else -> support.createFacadeForSyntheticFile(file)
		}

	private fun matches(
		psiText: String,
		bytes: ByteArray,
	): Boolean = normalize(psiText) == normalize(String(bytes, Charsets.UTF_8))

	private fun normalize(text: String): String = text.removePrefix(UTF8_BOM).replace("\r\n", "\n").replace('\r', '\n')

	private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
