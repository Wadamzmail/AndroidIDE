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

package dev.mutwakil.androidide.editor.schemes

import io.github.rosemoe.sora.editor.ts.LocalsCaptureSpec
import org.slf4j.LoggerFactory

/**
 * Provides local
 *
 * @author Akash Yadav
 */
object LocalCaptureSpecProvider {

  private val log = LoggerFactory.getLogger(LocalCaptureSpecProvider::class.java)

  @JvmStatic
  fun newLocalCaptureSpec(type: String): LocalsCaptureSpec {
    val lang =
      IDEColorSchemeProvider.getColorSchemeForType(type)?.languages?.get(type)
        ?: run {
          log.error(
            "Cannot create LocalsCaptureSpec. Failed to load current color scheme. Falling back to default implementation"
          )
          return LocalsCaptureSpec.DEFAULT
        }
    return SchemeLocalsCaptureSpec(lang)
  }

  /** Two of them for the same [lang] are equal, so that a language spec can be used again. */
  private data class SchemeLocalsCaptureSpec(private val lang: LanguageScheme) : LocalsCaptureSpec() {
    override fun isDefinitionCapture(captureName: String) = lang.isLocalDef(captureName)

    override fun isDefinitionValueCapture(captureName: String) = lang.isLocalDefVal(captureName)

    override fun isReferenceCapture(captureName: String) = lang.isLocalRef(captureName)

    override fun isScopeCapture(captureName: String) = lang.isLocalScope(captureName)

    override fun isMembersScopeCapture(captureName: String) = lang.isMembersScope(captureName)
  }
}
