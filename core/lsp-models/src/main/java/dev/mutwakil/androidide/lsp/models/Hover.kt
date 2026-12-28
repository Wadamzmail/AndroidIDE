package dev.mutwakil.androidide.lsp.models

import dev.mutwakil.androidide.lsp.CancellableRequestParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.progress.ICancelChecker
import java.nio.file.Path

/** Asks what the name at [position] in [file] is. */
data class HoverParams(
	val file: Path,
	val position: Position,
	override val cancelChecker: ICancelChecker,
) : CancellableRequestParams

/**
 * The quick documentation of one declaration.
 *
 * @property signature The declaration as its source would write it, without a body; empty if the server gave text only.
 * @property language The language of [signature], as a Markdown code block names it.
 * @property container The class or package that holds the declaration.
 */
data class Hover(
	val signature: String,
	val language: String,
	val documentation: Documentation = Documentation.EMPTY,
	val container: String? = null,
) {
	val isEmpty: Boolean
		get() = signature.isBlank() && documentation.isEmpty
}

/** A documentation comment as Markdown: its text, then what its block tags say, in the order they are shown. */
data class Documentation(
	val description: String,
	val sections: List<Section> = emptyList(),
) {
	val isEmpty: Boolean
		get() = description.isBlank() && sections.isEmpty()

	data class Section(
		val kind: SectionKind,
		val entries: List<String>,
	)

	companion object {
		@JvmField
		val EMPTY = Documentation("")
	}
}

/** The order here is the order on screen. */
enum class SectionKind {
	DEPRECATED,
	RECEIVER,
	PARAMETERS,
	PROPERTIES,
	RETURNS,
	THROWS,
	SAMPLES,
	SEE_ALSO,
	SINCE,
	AUTHORS,
}
