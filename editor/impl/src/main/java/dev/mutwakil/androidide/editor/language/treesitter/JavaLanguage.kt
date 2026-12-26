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

package dev.mutwakil.androidide.editor.language.treesitter

import dev.mutwakil.androidide.editor.language.newline.BraceIndent
import io.github.rosemoe.sora.text.ContentReference
import android.content.Context
import dev.mutwakil.androidide.editor.language.newline.TSBracketsHandler
import dev.mutwakil.androidide.editor.language.newline.TSCStyleBracketsHandler
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguage.Factory
import dev.mutwakil.androidide.editor.language.utils.CommonSymbolPairs
import dev.mutwakil.androidide.lsp.api.ILanguageServer
import dev.mutwakil.androidide.lsp.api.ILanguageServerRegistry
import dev.mutwakil.androidide.lsp.java.JavaLanguageServer
import com.itsaky.androidide.treesitter.java.TSLanguageJava
import io.github.rosemoe.sora.lang.Language.INTERRUPTION_LEVEL_SLIGHT
import io.github.rosemoe.sora.util.MyCharacter
import io.github.rosemoe.sora.widget.SymbolPairMatch

/**
 * Tree Sitter language specification for Java.
 *
 * @author Akash Yadav
 */
class JavaLanguage(context: Context) :
  TreeSitterLanguage(context, TSLanguageJava.getInstance(), TS_TYPE) {

  companion object {

    const val TS_TYPE = "java"

    @JvmField
    val FACTORY = Factory { JavaLanguage(it) }
  }

  override val languageServer: ILanguageServer?
    get() = ILanguageServerRegistry.default.getServer(JavaLanguageServer.SERVER_ID)

  override fun checkIsCompletionChar(c: Char): Boolean {
    return MyCharacter.isJavaIdentifierPart(c) || c == '.'
  }

  override fun getInterruptionLevel(): Int {
    return INTERRUPTION_LEVEL_SLIGHT
  }

  override fun getSymbolPairs(): SymbolPairMatch {
    return JavaSymbolPairs()
  }

  override fun getIndentAdvance(
    content: ContentReference,
    line: Int,
    column: Int,
    spaceCountOnLine: Int,
    tabCountOnLine: Int
  ): Int = BraceIndent.advance({ content.reference.getLine(it) }, line, column, getTabSize())

  override fun createNewlineHandlers(): Array<TSBracketsHandler> {
    return arrayOf(TSCStyleBracketsHandler(this))
  }

  internal open class JavaSymbolPairs : CommonSymbolPairs() {
    init {
      super.putPair('<', SymbolPair("<", ">"))
    }
  }
}
