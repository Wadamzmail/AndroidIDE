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

package io.github.rosemoe.sora.editor.ts.predicate

import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryMatch
import com.itsaky.androidide.treesitter.TSQueryPredicateStep

/**
 * Predicate runner for tree-sitter
 *
 * @author Rosemoe
 */
class Predicator(private val query: TSQuery) {

  /**
   * The predicates of each pattern, each with the 'Done' step that ends it
   */
  private val patternPredicates = mutableListOf<List<TsPredicateSteps>>()

  init {
    for (i in 0 until query.patternCount) {
      patternPredicates.add(split(query.getPredicatesForPattern(i).map {
        when (it.type) {
          TSQueryPredicateStep.Type.String -> TsClientPredicateStep(
            it.type,
            query.getStringValueForId(it.valueId)
          )

          TSQueryPredicateStep.Type.Capture -> TsClientPredicateStep(
            it.type,
            query.getCaptureNameForId(it.valueId),
            it.valueId
          )

          else -> TsClientPredicateStep(it.type, "")
        }
      }))
    }
  }

  private fun split(steps: List<TsClientPredicateStep>): List<TsPredicateSteps> {
    val predicates = mutableListOf<TsPredicateSteps>()
    var start = 0
    for (i in steps.indices) {
      if (steps[i].predicateType == TSQueryPredicateStep.Type.Done) {
        predicates.add(TsPredicateSteps(steps.subList(start, i + 1).toList()))
        start = i + 1
      }
    }
    return predicates
  }

  fun doPredicate(
    predicates: List<TsPredicate>,
    text: CharSequence,
    match: TSQueryMatch,
    syntheticCaptureContainer: TsSyntheticCaptureContainer = TsSyntheticCaptureContainer.EMPTY_IMMUTABLE_CONTAINER
  ): Boolean {
    val ofPattern = patternPredicates[match.patternIndex]
    for (i in ofPattern.indices) {
      for (j in predicates.indices) {
        when (predicates[j].doPredicate(query, text, match, ofPattern[i], syntheticCaptureContainer)) {
          PredicateResult.ACCEPT -> break
          PredicateResult.REJECT -> return false
          else -> {}
        }
      }
    }

    return true
  }

}
