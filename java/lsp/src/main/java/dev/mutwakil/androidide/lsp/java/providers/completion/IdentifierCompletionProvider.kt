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

import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import dev.mutwakil.androidide.lsp.api.IServerSettings
import dev.mutwakil.androidide.lsp.java.compiler.CompileTask
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionResult
import openjdk.source.util.TreePath
import java.nio.file.Path

/** @author Akash Yadav */
class IdentifierCompletionProvider(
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
    val list = mutableListOf<CompletionItem>()

    abortCompletionIfCancelled()

    val snippets =
      SnippetCompletionProvider(cursor, file, compiler, settings)
        .complete(task, path, partial, endsWithParen)
    list.addAll(snippets.items)

    val scopeMembers =
      ScopeCompletionProvider(file, cursor, compiler, settings)
        .complete(task, path, partial, endsWithParen)
    list.addAll(scopeMembers.items)

    abortCompletionIfCancelled()
    val staticImports =
      StaticImportCompletionProvider(file, cursor, compiler, settings, path.compilationUnit)
        .complete(task, path, partial, endsWithParen)
    list.addAll(staticImports.items)

    if (CompletionResult.TRIM_TO_MAX && list.size < CompletionResult.MAX_ITEMS) {
      val allLower: Boolean = settings.shouldMatchAllLowerCase()
      if (allLower || partial.isNotEmpty() && Character.isUpperCase(partial[0])) {

        abortCompletionIfCancelled()
        val classNames =
          ClassNamesCompletionProvider(file, cursor, compiler, settings, path.compilationUnit)
            .complete(task, path, partial, endsWithParen)
        list.addAll(classNames.items)
      }
    }

    abortCompletionIfCancelled()
    // A fully qualified name starts with a top level package.
    if (partial.isNotEmpty()) {
      for (child in compiler.importPathChildren().of("")) {
        val level = matchLevel(child.name, partial)
        if (!child.isClass && level != NO_MATCH) {
          list.add(packageItem(child.qualifiedName, level))
        }
      }
    }

    abortCompletionIfCancelled()
    val keywords =
      KeywordCompletionProvider(file, cursor, compiler, settings)
        .complete(task, path, partial, endsWithParen)
    list.addAll(keywords.items)

    return CompletionResult(list)
  }
}
