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

import android.content.Context
import android.content.res.AssetManager
import com.itsaky.androidide.treesitter.TSLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguageSpec
import dev.mutwakil.androidide.editor.language.treesitter.predicates.AnyOfPredicate
import dev.mutwakil.androidide.editor.language.treesitter.predicates.EqualPredicate
import dev.mutwakil.androidide.editor.language.treesitter.predicates.MatchPredicate
import dev.mutwakil.androidide.editor.language.treesitter.predicates.NotEqualPredicate
import dev.mutwakil.androidide.editor.language.treesitter.predicates.NotMatchPredicate
import io.github.rosemoe.sora.editor.ts.LocalsCaptureSpec
import io.github.rosemoe.sora.editor.ts.TsLanguageSpec
import org.slf4j.LoggerFactory
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * Provides language spec instances for tree sitter languages.
 *
 * @author Akash Yadav
 */
object LanguageSpecProvider {
	private const val BASE_SPEC_PATH = "editor/treesitter"
	private val log = LoggerFactory.getLogger(LanguageSpecProvider::class.java)

	private class SharedSpec(
		val spec: TreeSitterLanguageSpec,
		val lang: TSLanguage,
		val localsCaptureSpec: LocalsCaptureSpec,
	)

	/** The last spec of each of the app's own languages, by type. */
	private val sharedSpecs = ConcurrentHashMap<String, SharedSpec>()

	/**
	 * The spec of one of the app's own languages. To create its queries takes hundreds of milliseconds for
	 * some languages, so the files of a type share them. Whoever gets the spec has to close it.
	 */
	@JvmStatic
	@JvmOverloads
	fun getLanguageSpec(
		context: Context,
		type: String,
		lang: TSLanguage,
		localsCaptureSpec: LocalsCaptureSpec = LocalsCaptureSpec.DEFAULT,
	): TreeSitterLanguageSpec {
		// Whoever needs the same type meanwhile waits here, and then uses it too
		val shared =
			sharedSpecs.compute(type) { _, last ->
				if (last != null && last.lang === lang && last.localsCaptureSpec == localsCaptureSpec && last.spec.share()) {
					return@compute last
				}
				// The color scheme changed. If this fails, the map keeps the last one, which must stay open then.
				val spec = getLanguageSpec(context.assets, "${BASE_SPEC_PATH}/$type", lang, localsCaptureSpec)
				// One use is the caller's, and the other is this map's
				spec.share()
				// The files that still use the last one keep it open
				last?.spec?.close()
				SharedSpec(spec, lang, localsCaptureSpec)
			}
		return shared!!.spec
	}

	/** Loads the queries in [queriesDir] of [assets], which may be a plugin's assets. */
	@JvmStatic
	@JvmOverloads
	fun getLanguageSpec(
		assets: AssetManager,
		queriesDir: String,
		lang: TSLanguage,
		localsCaptureSpec: LocalsCaptureSpec = LocalsCaptureSpec.DEFAULT,
	): TreeSitterLanguageSpec {
		val editorLangSpec =
			TsLanguageSpec(
				language = lang,
				highlightScmSource = readScheme(assets, queriesDir, "highlights"),
				localsScmSource = readScheme(assets, queriesDir, "locals"),
				codeBlocksScmSource = readScheme(assets, queriesDir, "blocks"),
				bracketsScmSource = readScheme(assets, queriesDir, "brackets"),
				localsCaptureSpec = localsCaptureSpec,
				predicates =
					listOf(
						MatchPredicate,
						NotMatchPredicate,
						EqualPredicate,
						NotEqualPredicate,
						AnyOfPredicate,
					),
			)
		try {
			return TreeSitterLanguageSpec(
				spec = editorLangSpec,
				indentsQueryScm = readScheme(assets, queriesDir, "indents"),
			)
		} catch (e: Throwable) {
			editorLangSpec.close()
			throw e
		}
	}

	private fun readScheme(
		assets: AssetManager,
		queriesDir: String,
		name: String,
	): String =
		try {
			assets.open("$queriesDir/$name.scm").reader().readText()
		} catch (e: Exception) {
			if (e !is FileNotFoundException) {
				// log everything except FileNotFoundException
				log.error("Failed to read scheme file {} in {}", name, queriesDir, e)
			}
			""
		}
}
