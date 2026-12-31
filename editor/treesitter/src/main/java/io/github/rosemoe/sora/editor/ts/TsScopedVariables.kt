/*******************************************************************************
 *    sora-editor - the awesome code editor for Android
 *    https://github.com/Rosemoe/sora-editor
 *    Copyright (C) 2020-2023  Rosemoe
 *
 *     This library is free software; you can redistribute it and/or
 *     modify it under the terms of the GNU Lesser General Public
 *     License as published by the Free Software Foundation; either
 *     version 2.1 of the License, or (at your option) any later version.
 *
 *     This library is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *     Lesser General Public License for more details.
 *
 *     You should have received a copy of the GNU Lesser General Public
 *     License along with this library; if not, write to the Free Software
 *     Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301
 *     USA
 *
 *     Please contact Rosemoe by email 2073412493@qq.com if you need
 *     additional information or have any questions
 ******************************************************************************/

package io.github.rosemoe.sora.editor.ts

import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSTree
import dev.mutwakil.androidide.treesitter.api.TreeSitterNode
import dev.mutwakil.androidide.treesitter.api.TreeSitterQueryCapture
import dev.mutwakil.androidide.treesitter.api.safeExecQueryCursor
import java.util.Stack

/** What is needed of a capture. Each question to its node is a native call, and sorting would ask many. */
private class Capture(
  val pattern: Int,
  val startIndex: Int,
  val endIndex: Int,
  val listStartIndex: Int
)

/**
 * Class for storing tree-sitter variables. This class tracks the positions and scopes
 * of variables and find definitions.
 *
 * @author Rosemoe
 * @param tree The parsed tree
 * @param text The current text for tree
 * @param spec Language specification, which should the same as highlighter's
 * @param isCancelled Asked throughout the analysis. Once true, the analysis stops and its result is
 *   incomplete, so the caller must not use it.
 */
class TsScopedVariables(
  tree: TSTree,
  text: CharSequence,
  val spec: TsLanguageSpec,
  isCancelled: () -> Boolean = { false },
) {

  private val rootScope: Scope

  init {
    val rootNode = tree.rootNode
    var needsWalk = true
    rootScope = if (rootNode.canAccess()) {
      Scope(0, rootNode.endByte / 2)
    } else {
      needsWalk = false
      Scope(0, 0)
    }

    val locals = if (needsWalk) spec.localsQuery else null
    if (locals != null) {
      TSQueryCursor.create().use { cursor ->

        val captures = mutableListOf<Capture>()
        cursor.safeExecQueryCursor(
          query = locals.query,
          tree = tree,
          recycleNodeAfterUse = true,
          matchCondition = { !isCancelled() },
          onClosedOrEdited = { captures.clear() },
          debugName = "TsScopedVariables.init()"
        ) { match ->

          if (locals.predicator.doPredicate(spec.predicates, text, match)) {
            for (capture in match.captures) {
              val pattern = locals.indexInAll(capture.index)
              if (pattern in spec.localsScopeIndices || pattern in spec.localsMembersScopeIndices || pattern in spec.localsDefinitionIndices) {
                val node = capture.node
                captures.add(
                  Capture(
                    pattern,
                    node.startByte / 2,
                    node.endByte / 2,
                    if (pattern in spec.localsListDefinitionIndices) node.parent.parent.startByte / 2 else -1
                  )
                )
              }
              (capture as? TreeSitterQueryCapture?)?.recycle()
            }
          }
        }

        captures.sortBy { it.startIndex }
        val scopeStack = Stack<Scope>()

        scopeStack.push(rootScope)
        for (capture in captures) {
          if (isCancelled()) break
          val startIndex = capture.startIndex
          val endIndex = capture.endIndex
          while (scopeStack.size > 1 && startIndex >= scopeStack.peek().endIndex) {
            scopeStack.pop()
          }
          val pattern = capture.pattern
          if (pattern in spec.localsScopeIndices) {
            val newScope = Scope(startIndex, endIndex)
            scopeStack.peek().childScopes.add(newScope)
            scopeStack.push(newScope)
          } else if (pattern in spec.localsMembersScopeIndices) {
            val newScope = Scope(startIndex, endIndex, true)
            scopeStack.peek().childScopes.add(newScope)
            scopeStack.push(newScope)
          } else if (pattern in spec.localsDefinitionIndices) {
            val scope = if (pattern in spec.localsMemberDefinitionIndices) {
              scopeStack.lastOrNull { it.forMembers } ?: rootScope
            } else scopeStack.peek()
            val name = text.substring(startIndex, endIndex)
            scope.variables.add(ScopedVariable(
              name,
              when {
                scope.forMembers -> scope.startIndex
                pattern in spec.localsListDefinitionIndices -> capture.listStartIndex
                else -> startIndex
              },
              scope.endIndex,
              startIndex,
              pattern,
              kind = spec.localsKindOf(pattern)
            ))
          }
        }
      }
    }

    (rootNode as? TreeSitterNode?)?.recycle()
  }

  data class Scope(
    val startIndex: Int,
    val endIndex: Int,
    val forMembers: Boolean = false,
    val variables: MutableList<ScopedVariable> = mutableListOf(),
    val childScopes: MutableList<Scope> = mutableListOf()
  ) {

    /** The child that has all of the range. The children are in order, and none is in another. */
    internal fun childAt(startIndex: Int, endIndex: Int): Scope? {
      var low = 0
      var high = childScopes.size - 1
      while (low <= high) {
        val middle = (low + high) ushr 1
        val scope = childScopes[middle]
        when {
          scope.endIndex < endIndex -> low = middle + 1
          scope.startIndex > startIndex -> high = middle - 1
          else -> return scope
        }
      }
      return null
    }
  }

  /**
   * @property startIndex where the [name] is in its definition
   * @property definitionPattern the capture that found the definition
   */
  data class ScopedVariable(
    val name: String,
    val scopeStartIndex: Int,
    val scopeEndIndex: Int,
    val startIndex: Int,
    val definitionPattern: Int,
    val kind: String? = null
  ) {
    private var highlightPattern = UNKNOWN

    /**
     * The first capture that gives the definition a style, or -1. Only few definitions are asked for it,
     * those of the names on the lines that are shown, so [find] looks for it the first time.
     */
    @Synchronized
    fun highlightPattern(find: (ScopedVariable) -> Int): Int {
      if (highlightPattern == UNKNOWN) highlightPattern = find(this)
      return highlightPattern
    }

    private companion object {
      const val UNKNOWN = -2
    }
  }

  /** The innermost definition of [name] of the [kind] of the reference to it, if it has one. */
  fun findDefinition(startIndex: Int, endIndex: Int, name: String, kind: String? = null): ScopedVariable? {
    var definition: ScopedVariable? = null
    var currentScope: Scope? = rootScope
    while (currentScope != null) {
      for (variable in currentScope.variables) {
        if (variable.scopeStartIndex > startIndex) {
          break
        }
        if (variable.scopeStartIndex <= startIndex && variable.scopeEndIndex >= endIndex && variable.name == name && variable.kind == kind) {
          definition = variable
          // Do not break here: name can be shadowed in some languages
        }
      }
      currentScope = currentScope.childAt(startIndex, endIndex)
    }
    return definition
  }

}