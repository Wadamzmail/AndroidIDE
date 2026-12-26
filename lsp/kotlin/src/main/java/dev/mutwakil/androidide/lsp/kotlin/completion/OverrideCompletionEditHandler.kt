package dev.mutwakil.androidide.lsp.kotlin.completion

import dev.mutwakil.androidide.lsp.kotlin.utils.AnalysisContext
import dev.mutwakil.androidide.lsp.kotlin.utils.insertAfter
import dev.mutwakil.androidide.lsp.kotlin.utils.insertBefore
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.TextEdit
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import org.jetbrains.kotlin.psi.KtFile

internal class OverrideCompletionEditHandler(
	analysisContext: AnalysisContext,
	internal val imports: Set<String>,
) : AdvancedKotlinEditHandler(analysisContext) {
	context(ctx: AnalysisContext)
	override fun computeEdits(
		ktFile: KtFile,
		item: CompletionItem,
	): List<TextEdit> {
		if (imports.isEmpty()) {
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
		if (missing.isEmpty()) {
			return emptyList()
		}

		val newline = System.lineSeparator()
		val importText = missing.joinToString(separator = newline, postfix = newline) { "import $it" }
		val firstImport = directives.firstOrNull()
		if (firstImport != null) {
			return insertBefore(firstImport, importText)
		}

		val packageDirective = ktFile.packageDirective
		if (packageDirective != null) {
			val text = if (ktFile.packageFqName.isRoot) importText else newline + importText.trimEnd()
			return insertAfter(packageDirective, text)
		}

		return listOf(
			TextEdit(
				Range(Position(0, 0), Position(0, 0)),
				importText,
			),
		)
	}
}
