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
import dev.mutwakil.androidide.lsp.java.edits.MultipleClassImportEditHandler
import dev.mutwakil.androidide.lsp.java.models.JavaCompletionItem
import dev.mutwakil.androidide.lsp.java.utils.JavaPoetUtils.Companion.buildMethod
import dev.mutwakil.androidide.lsp.java.utils.JavaPoetUtils.Companion.print
import dev.mutwakil.androidide.lsp.java.utils.ScopeHelper
import dev.mutwakil.androidide.lsp.java.utils.TreeUtils
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.InsertTextFormat.SNIPPET
import dev.mutwakil.androidide.lsp.models.MatchLevel
import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import dev.mutwakil.androidide.progress.ProgressManager.Companion.abortIfCancelled
import com.squareup.javapoet.MethodSpec.Builder
import jdkx.lang.model.element.ElementKind.METHOD
import jdkx.lang.model.element.ExecutableElement
import jdkx.lang.model.element.Modifier.FINAL
import jdkx.lang.model.element.Modifier.PRIVATE
import jdkx.lang.model.element.Modifier.STATIC
import jdkx.lang.model.type.DeclaredType
import openjdk.source.tree.ClassTree
import openjdk.source.tree.ErroneousTree
import openjdk.source.tree.Tree
import openjdk.source.util.TreePath
import openjdk.source.util.Trees
import openjdk.tools.javac.code.Flags
import openjdk.tools.javac.code.Symbol.MethodSymbol
import java.nio.file.Path
import java.util.function.Predicate

/**
 * Provides completions using [openjdk.source.tree.Scope].
 *
 * @author Akash Yadav
 */
class ScopeCompletionProvider(
  completingFile: Path,
  cursor: Long,
  compiler: JavaCompilerService,
  settings: IServerSettings,
) : IJavaCompletionProvider(cursor, completingFile, compiler, settings) {

  override fun doComplete(
    task: CompileTask,
    path: TreePath,
    partial: String,
    endsWithParen: Boolean,
  ): CompletionResult {
    val trees = Trees.instance(task.task)
    val list: MutableList<CompletionItem> = ArrayList()
    val scope = trees.getScope(path)
    val matchLevels = HashMap<String, MatchLevel>()
    val filter =
      Predicate<CharSequence?> {
        if (it == null || it.isEmpty()) {
          return@Predicate false
        }

        var name = it
        if (it.contains('(')) {
          name = it.substring(0, it.lastIndexOf('('))
        }
        val level = matchLevel(name,partial)
        matchLevels[name.toString()] = level
        return@Predicate level != NO_MATCH
      }

    abortIfCancelled()
    abortCompletionIfCancelled()
    for (member in ScopeHelper.scopeMembers(task, scope, filter)) {
      var name = member.simpleName.toString()
      if (name.contains('(')) {
        name = name.substring(0, name.lastIndexOf('('))
      }

      val matchLevel = matchLevels.getOrDefault(name, NO_MATCH)

      if (member.kind == METHOD) {
        val method = overridable(task, member as ExecutableElement)
        var parentPath = path.parentPath /*method*/.parentPath /*class*/
        if (parentPath.leaf is ErroneousTree) {
          // A record has no fields, so the name is an error in it until the method is complete.
          parentPath = parentPath.parentPath
        }
        list.add(overrideIfPossible(task, parentPath, method, endsWithParen, matchLevel, partial))
      } else {
        list.add(item(task, member, matchLevel))
      }
    }

    log.info("...found  {} scope members", list.size)

    return CompletionResult(list)
  }

  /**
   * What declaring [method] would override: javac adds `toString` and the like to a record without
   * them, as final methods of its own.
   */
  private fun overridable(
    task: CompileTask,
    method: ExecutableElement,
  ): ExecutableElement {
    if ((method as MethodSymbol).flags() and Flags.GENERATED_MEMBER.toLong() == 0L) {
      return method
    }
    val record = task.task.elements.getTypeElement("java.lang.Record") ?: return method
    return record.enclosedElements.filterIsInstance<ExecutableElement>().firstOrNull {
      it.simpleName == method.simpleName && it.parameters.size == method.parameters.size
    } ?: method
  }

  /**
   * Override the given method if it is overridable.
   *
   * @param task The compilation task.
   * @param parentPath The tree path of the parent class.
   * @param method The method to override if possible.
   * @param endsWithParen Does the statement at cursor ends with a parenthesis?
   * @return The completion item.
   */
  private fun overrideIfPossible(
    task: CompileTask,
    parentPath: TreePath,
    method: ExecutableElement,
    endsWithParen: Boolean,
    matchLevel: MatchLevel,
    partial: String
  ): CompletionItem {
    if (!TreeUtils.isType(parentPath.leaf) || parentPath.leaf.kind in INTERFACES) {
      // Can only override if the cursor is directly in a class declaration. A method with a body needs
      // `default` in an interface, which the override is not generated with.
      return method(task, listOf(method), !endsWithParen, matchLevel, partial)
    }

    abortIfCancelled()
    abortCompletionIfCancelled()
    val types = task.task.types
    val parentElement =
      Trees.instance(task.task).getElement(parentPath)
        ?: // Can't get further information for overriding this method
        return method(task, listOf(method), !endsWithParen, matchLevel, partial)
    val type = parentElement.asType() as DeclaredType
    val enclosing = method.enclosingElement
    val isFinalClass = enclosing.modifiers.contains(FINAL)
    val isNotOverridable =
      (method.modifiers.contains(STATIC) ||
          method.modifiers.contains(FINAL) ||
          method.modifiers.contains(PRIVATE))
    if (
      isFinalClass ||
      isNotOverridable ||
      enclosing == parentElement || // It is declared here already
      !types.isSubtype(types.erasure(type), types.erasure(enclosing.asType())) ||
      parentPath.leaf !is ClassTree
    ) {
      // Override is not possible
      return method(task, listOf(method), !endsWithParen, matchLevel, partial)
    }

    // Print the method details and the annotations
    // Print the method details and the annotations
    val builder: Builder
    try {
      builder = buildMethod(method, types, type)
    } catch (error: Throwable) {
      log.error("Cannot override method:{} err={}", method.simpleName, error.message)
      return method(task, listOf(method), !endsWithParen, matchLevel, partial)
    }

    val imports = mutableSetOf<String>()
    val methodSpec = builder.build()
    val insertText = print(methodSpec, imports, false)

    abortIfCancelled()
    abortCompletionIfCancelled()

    val item = JavaCompletionItem()
    item.ideLabel = methodSpec.name
    item.completionKind = dev.mutwakil.androidide.lsp.models.CompletionItemKind.METHOD
    item.detail = method.returnType.toString() + " " + method
    item.ideSortText = item.ideLabel
    item.insertText = insertText
    item.insertTextFormat = SNIPPET
    item.snippetDescription = describeSnippet(partial)
    item.matchLevel = matchLevel
    item.data = data(task, method, 1)
    if (item.additionalTextEdits == null) {
      item.additionalTextEdits = mutableListOf()
    }

    imports.removeIf { "java.lang." == it || fileImports.contains(it) || filePackage == it }
    item.additionalEditHandler = MultipleClassImportEditHandler(imports, fileImports, file)
    return item
  }

  private companion object {
    val INTERFACES = setOf(Tree.Kind.INTERFACE, Tree.Kind.ANNOTATION_TYPE)
  }
}
