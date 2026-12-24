package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.insertAfter
import dev.mutwakil.androidide.lsp.kotlin.utils.insertBefore
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.TextEdit
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import org.jetbrains.kotlin.psi.KtFile
import org.slf4j.LoggerFactory

internal class OverrideCompletionEditHandler(
	analysisContext: AnalysisContext,
	internal val imports: Set<String>,
) : AdvancedKotlinEditHandler(analysisContext) {
	private val logger = LoggerFactory.getLogger("OverrideCompletionEditHandler")

	context(ctx: AnalysisContext)
	override fun computeEdits(
		ktFile: KtFile,
		item: CompletionItem,
	): List<TextEdit> {
		logger.debug(
			"Override import edit: start file={} package={} requestedImports={} item={}",
			ktFile.name,
			ktFile.packageFqName,
			imports,
			item.ideLabel,
		)
		if (imports.isEmpty()) {
			logger.debug("Override import edit: no imports requested")
			return emptyList()
		}

		val directives = ktFile.importDirectives
		val existing =
			directives.mapNotNull { directive ->
				directive.importedFqName?.asString()?.let { it to directive.isAllUnder }
			}
		val missing =
			imports
				.filter { fqName ->
					val packageName = fqName.substringBeforeLast('.')
					packageName != ktFile.packageFqName.asString() &&
						existing.none { (existingName, isAllUnder) ->
							existingName == fqName || (isAllUnder && existingName == packageName)
						}
				}.sorted()
		logger.debug("Override import edit: existingImports={} missingImports={}", existing, missing)
		if (missing.isEmpty()) {
			logger.debug("Override import edit: all requested imports already satisfied")
			return emptyList()
		}

		val newline = System.lineSeparator()
		val importText = missing.joinToString(separator = newline, postfix = newline) { "import $it" }
		val firstImport = directives.firstOrNull()
		if (firstImport != null) {
			logger.debug("Override import edit: inserting before first import at range={}", firstImport.textRange)
			return insertBefore(firstImport, importText)
		}

		val packageDirective = ktFile.packageDirective
		if (packageDirective != null) {
			val text = if (ktFile.packageFqName.isRoot) importText else newline + importText.trimEnd()
			logger.debug(
				"Override import edit: inserting after package directive at range={} text='{}'",
				packageDirective.textRange,
				text.replace("\n", "\\n"),
			)
			return insertAfter(packageDirective, text)
		}

		logger.debug("Override import edit: inserting at file start text='{}'", importText.replace("\n", "\\n"))
		return listOf(
			TextEdit(
				Range(Position(0, 0), Position(0, 0)),
				importText,
			),
		)
	}
}
