/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.lsp.java.providers.completion

import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.api.describeSnippet
import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.InsertTextFormat
import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import openjdk.source.util.TreePath
import openjdk.tools.javac.code.Source.Feature
import java.nio.file.Path

/**
 * Provides keyword completions.
 *
 * @author Akash Yadav
 */
class KeywordCompletionProvider(
  completingFile: Path,
  cursor: Long,
  compiler: JavaCompilerService,
  settings: IServerSettings
) : IJavaCompletionProvider(cursor, completingFile, compiler, settings) {

  override fun doComplete(
    task: CompileTask,
    path: TreePath,
    partial: String,
    endsWithParen: Boolean,
  ): CompletionResult {

    if (partial.isBlank()) {
      return CompletionResult.EMPTY
    }

    val languageLevel = compiler.languageLevel
    val beforePartial = textBefore(path, partial)

    abortCompletionIfCancelled()
    val list = mutableListOf<CompletionItem>()
    for (keyword in JavaKeywords.at(path, beforePartial, languageLevel)) {
      if (matchLevel(keyword, partial) != NO_MATCH) {
        list.add(keyword(keyword, partial, 100))
      }
    }

    stringTemplateProcessor(task, path, partial)?.let { list.add(it) }

    return CompletionResult(list)
  }

  /** The source up to the [partial] name at the cursor. */
  private fun textBefore(
    path: TreePath,
    partial: String,
  ): CharSequence {
    val source = path.compilationUnit.sourceFile.getCharContent(true)
    return source.subSequence(0, (cursor.toInt() - partial.length).coerceIn(0, source.length))
  }

  /** `STR."..."`, where the class path has string templates: Android's does not. */
  private fun stringTemplateProcessor(
    task: CompileTask,
    path: TreePath,
    partial: String,
  ): CompletionItem? {
    if (JavaKeywords.contextOf(path) != JavaKeywords.Context.METHOD_BODY ||
      !compiler.languageLevel.supports(Feature.STRING_TEMPLATES) ||
      task.task.elements.getTypeElement("java.lang.StringTemplate") == null
    ) {
      return null
    }
    val matchLevel = matchLevel("STR", partial)
    if (matchLevel == NO_MATCH) {
      return null
    }
    return keyword("STR", partial, matchLevel).apply {
      detail = "String template"
      insertText = "STR.\"$0\""
      insertTextFormat = InsertTextFormat.SNIPPET
      snippetDescription = describeSnippet(partial)
    }
  }
}
