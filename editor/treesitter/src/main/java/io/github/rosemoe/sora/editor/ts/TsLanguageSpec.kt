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

import androidx.collection.IntSet
import androidx.collection.MutableIntSet
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryError
import io.github.rosemoe.sora.editor.ts.predicate.Predicator
import io.github.rosemoe.sora.editor.ts.predicate.TsPredicate
import io.github.rosemoe.sora.editor.ts.predicate.builtin.MatchPredicate
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Language specification for tree-sitter highlighter. This specification covers language code
 * parsing, highlighting captures and local variable tracking descriptions.
 *
 * Note that you must use ASCII characters in your scm sources. Otherwise, an [IllegalArgumentException] is
 * thrown.
 * Be careful that this should be closed to avoid native memory leaks.
 *
 * @author Rosemoe
 * @param language The tree-sitter language instance to be used for parsing
 * @param highlightScmSource The scm source code for highlighting tree nodes
 * @param codeBlocksScmSource The scm source for capturing code blocks.
 *                          All captured nodes are considered to be a code block.
 *                          Capture named with '.marked' suffix will have its last terminal node's start position as its scope end
 * @param bracketsScmSource The scm source for capturing brackets. Capture named 'editor.brackets.open' and 'editor.brackets.close' are used to compute bracket pairs
 * @param localsScmSource The scm source code for tracking local variables
 * @param localsCaptureSpec Custom specification for locals scm file
 * @param predicates Client custom predicate implementations
 */
open class TsLanguageSpec(
  val language: TSLanguage,
  highlightScmSource: String,
  codeBlocksScmSource: String = "",
  bracketsScmSource: String = "",
  localsScmSource: String = "",
  localsCaptureSpec: LocalsCaptureSpec = LocalsCaptureSpec.DEFAULT,
  val predicates: List<TsPredicate> = listOf(MatchPredicate)
) : Closeable {

  /**
   * The generated scm source code for querying
   */
  val querySource = localsScmSource + "\n" + highlightScmSource

  /**
   * Offset of highlighting scm source code in [querySource]
   */
  val highlightScmOffset = localsScmSource.encodeToByteArray().size + 1

  /**
   * The actual [TSQuery] object
   */
  val tsQuery = TSQuery.create(language, querySource)

  private val localsSource = localsScmSource
  private val preparedLocals = AtomicReference<LocalsQuery?>()

  /**
   * The first index of highlighting pattern
   */
  val highlightPatternOffset: Int

  /**
   * Indices of variable definition patterns
   */
  val localsDefinitionIndices: IntSet get() = _localsDefinitionIndices
  private val _localsDefinitionIndices = MutableIntSet()

  /**
   * Indices of variable reference patterns
   */
  val localsReferenceIndices: IntSet get() = _localsReferenceIndices
  private val _localsReferenceIndices = MutableIntSet()

  /**
   * Indices of variable scope patterns
   */
  val localsScopeIndices: IntSet get() = _localsScopeIndices
  private val _localsScopeIndices = MutableIntSet()

  /**
   * Indices of weak variable scope patterns
   * @see [LocalsCaptureSpec.isMembersScopeCapture] for more information
   */
  val localsMembersScopeIndices: IntSet get() = _localsMembersScopeIndices
  private val _localsMembersScopeIndices = MutableIntSet()

  /**
   * The kinds of the definitions and references that only go with each other: the last word of their
   * names, by capture index. For example, `reference.method` only finds a `definition.member.method`,
   * and a plain `reference` finds neither, so a method and a variable can have the same name.
   */
  private val localsKinds = mutableMapOf<Int, String>()

  /**
   * Indices of the definitions, named `definition.member.*`, that are in the scope of the members
   * around them and not in the innermost one, which is that of their own declaration.
   */
  val localsMemberDefinitionIndices: IntSet get() = _localsMemberDefinitionIndices
  private val _localsMemberDefinitionIndices = MutableIntSet()

  /**
   * Indices of the definitions, named `definition.list.*`, that are visible from the start of the list
   * they are in, as the type parameters of a declaration are. The list is two nodes above the name.
   */
  val localsListDefinitionIndices: IntSet get() = _localsListDefinitionIndices
  private val _localsListDefinitionIndices = MutableIntSet()

  /** The kind of the definition or reference [captureIndex], or null if it has none. */
  fun localsKindOf(captureIndex: Int): String? = localsKinds[captureIndex]

  /**
   * Indices of variable definition-value patterns. Currently unused in analysis.
   */
  val localsDefinitionValueIndices: IntSet get() = _localsDefinitionValueIndices
  private val _localsDefinitionValueIndices = MutableIntSet()

  /**
   * Indices of captures whose names end with `.container`. The captures inside such a node are
   * styled too, as in a string with templates, and the rest of its text as the container.
   */
  val containerIndices: IntSet get() = _containerIndices
  private val _containerIndices = MutableIntSet()

  /**
   * Indices of captures whose names start with `_`, which are for predicates only
   */
  val helperIndices: IntSet get() = _helperIndices
  private val _helperIndices = MutableIntSet()

  /** Whether the capture [captureIndex] gives text a style: it is neither for locals only nor for predicates only. */
  internal fun isStyled(captureIndex: Int): Boolean =
    captureIndex !in localsScopeIndices && captureIndex !in localsMembersScopeIndices &&
        captureIndex !in localsDefinitionIndices && captureIndex !in localsDefinitionValueIndices &&
        captureIndex !in helperIndices

  val blocksQuery = if (codeBlocksScmSource.isBlank()) {
    TSQuery.EMPTY
  } else TSQuery.create(language, codeBlocksScmSource)

  val bracketsQuery = if (bracketsScmSource.isBlank()) {
    TSQuery.EMPTY
  } else TSQuery.create(language, bracketsScmSource)

  init {
    // Check the queries before access
    try {
      blocksQuery.validateOrThrow("code-blocks")
      bracketsQuery.validateOrThrow("brackets")
      querySource.forEach {
        if (it > 0xFF.toChar()) {
          throw IllegalArgumentException("use non-ASCII characters in scm source is unexpected")
        }
      }
      if (!tsQuery.canAccess()) {
        throw IllegalArgumentException("Syntax highlights query is invalid, errOffset=" + tsQuery.errorOffset + ", errType=" + tsQuery.errorType)
      }
      if (tsQuery.errorType != TSQueryError.None) {
        val region = if (tsQuery.errorOffset < highlightScmOffset) "locals" else "highlight"
        val offset =
          if (tsQuery.errorOffset < highlightScmOffset) tsQuery.errorOffset else tsQuery.errorOffset - highlightScmOffset
        throw IllegalArgumentException(
          "bad scm sources: error ${tsQuery.errorType.name} occurs in $region range at offset $offset")
      }
    } catch (e: IllegalArgumentException) {
      tsQuery.close()
      blocksQuery.close()
      bracketsQuery.close()
      throw e
    }
  }

  val queryPredicator = Predicator(tsQuery)

  val blocksPredicator = Predicator(blocksQuery)

  val bracketsPredicator = Predicator(bracketsQuery)

  /**
   * Close flag
   */
  val closed: Boolean get() = isClosed.get()
  private val isClosed = AtomicBoolean()

  /** The owner, until it [closes][close] this, and each one that still runs the queries in the background. */
  private val users = AtomicInteger(1)

  /** Called once nothing uses the queries and the [language] any more, on any thread. */
  @Volatile
  var onFreed: () -> Unit = {}

  private val allLocals = LocalsQuery(tsQuery, queryPredicator, null)

  /**
   * What finds the locals: the patterns for them alone once those are [prepared][prepareLocals], or all.
   * It is null if the language has no locals.
   */
  internal val localsQuery: LocalsQuery?
    get() = if (localsDefinitionIndices.isEmpty()) null else preparedLocals.get() ?: allLocals

  /**
   * Creates a query of the patterns for locals alone. The locals are looked for in the whole text after each
   * edit, and in some languages it takes many times longer to run all the patterns. It is slow to create a
   * query, so this is for a background thread, once there is something to show. That has to [acquire] this.
   */
  internal fun prepareLocals() = synchronized(preparedLocals) {
    if (closed || localsDefinitionIndices.isEmpty() || preparedLocals.get() != null) return@synchronized
    val query = TSQuery.create(language, localsSource)
    val indicesByName = (0 until tsQuery.captureCount).associateBy(tsQuery::getCaptureNameForId)
    val indices = IntArray(query.captureCount) { indicesByName.getValue(query.getCaptureNameForId(it)) }
    preparedLocals.set(LocalsQuery(query, Predicator(query), indices))
  }

  init {
    var highlightOffset = 0
    for (i in 0 until tsQuery.captureCount) {
      // Only locals in localsScm are taken down
      val name = tsQuery.getCaptureNameForId(i)
      if (localsCaptureSpec.isDefinitionCapture(name)) {
        _localsDefinitionIndices.add(i)
      } else if (localsCaptureSpec.isReferenceCapture(name)) {
        _localsReferenceIndices.add(i)
      } else if (localsCaptureSpec.isScopeCapture(name)) {
        _localsScopeIndices.add(i)
      } else if (localsCaptureSpec.isDefinitionValueCapture(name)) {
        _localsDefinitionValueIndices.add(i)
      } else if (localsCaptureSpec.isMembersScopeCapture(name)) {
        _localsMembersScopeIndices.add(i)
      } else if (name.endsWith(".container")) {
        _containerIndices.add(i)
      } else if (name.startsWith("_")) {
        _helperIndices.add(i)
      }
    }
    val names = (0 until tsQuery.captureCount).associateWith(tsQuery::getCaptureNameForId)
    val definitions = names.filterKeys { it in localsDefinitionIndices }
    localsKinds.putAll(LocalsKinds.of(definitions, names.filterKeys { it in localsReferenceIndices }))
    for ((i, name) in definitions) {
      if (".member." in name) _localsMemberDefinitionIndices.add(i)
      if (".list." in name) _localsListDefinitionIndices.add(i)
    }
    for (i in 0 until tsQuery.patternCount) {
      if (tsQuery.getStartByteForPattern(i) < highlightScmOffset) {
        highlightOffset++
      }
    }
    highlightPatternOffset = highlightOffset
  }

  /** Keeps the native objects until [release], even if this is closed meanwhile. Returns false if they are freed. */
  internal fun acquire(): Boolean = users.getAndUpdate { if (it == 0) 0 else it + 1 } > 0

  internal fun release() {
    if (users.decrementAndGet() == 0) free()
  }

  /** Lets nobody new use this. The native objects are freed once the last one that uses them is done. */
  override fun close() {
    if (isClosed.compareAndSet(false, true)) release()
  }

  private fun free() {
    preparedLocals.getAndSet(null)?.query?.close()
    tsQuery.close()
    blocksQuery.close()
    bracketsQuery.close()
    onFreed()
  }

  /** @param indices the index that each capture of the [query] has in the query of all patterns, if they differ */
  internal class LocalsQuery(val query: TSQuery, val predicator: Predicator, private val indices: IntArray?) {
    fun indexInAll(index: Int): Int = indices?.get(index) ?: index
  }

}
