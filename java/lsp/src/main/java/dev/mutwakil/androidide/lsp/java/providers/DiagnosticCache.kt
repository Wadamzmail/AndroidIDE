package dev.mutwakil.androidide.lsp.java.providers

import dev.mutwakil.androidide.lsp.models.DiagnosticResult
import java.nio.file.Path
import java.time.Instant

/** The last diagnostics, and when each file was analyzed. */
internal class DiagnosticCache {
	private val analyzedAt = HashMap<Path, Instant>()

	/** The last result put here, for any file. */
	@get:Synchronized
	var latest: DiagnosticResult = DiagnosticResult.NO_UPDATE
		private set

	/** Read it before an analysis and pass it to [put] after. */
	@get:Synchronized
	var generation = 0
		private set

	/** The last diagnostics, or null when [file] has changed since it was analyzed. */
	@Synchronized
	fun get(
		file: Path,
		modifiedAt: Instant,
	): DiagnosticResult? = if (analyzedAt[file]?.isAfter(modifiedAt) == true) latest else null

	/**
	 * Keeps [result], unless [invalidate] ran since [generation]: the analysis read what is now outdated.
	 *
	 * @param startedAt When the analysis started, so that an edit made during it counts as a change.
	 */
	@Synchronized
	fun put(
		file: Path,
		result: DiagnosticResult,
		generation: Int,
		startedAt: Instant,
	) {
		if (generation != this.generation) return
		latest = result
		analyzedAt[file] = startedAt
	}

	@Synchronized
	fun forget(file: Path) {
		analyzedAt.remove(file)
	}

	/** Makes every file count as not analyzed, including those being analyzed now. */
	@Synchronized
	fun invalidate() {
		generation++
		analyzedAt.clear()
	}
}
