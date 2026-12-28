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

package dev.mutwakil.androidide.lsp.xml.providers.completion.layout

import com.android.aaptcompiler.ResourcePathData
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.lsp.api.ICompletionProvider
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.models.MatchLevel.NO_MATCH
import dev.mutwakil.androidide.lsp.xml.providers.completion.match
import dev.mutwakil.androidide.lsp.xml.utils.XmlUtils.NodeType
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.utils.ClassTrie
import dev.mutwakil.androidide.xml.internal.widgets.DefaultWidgetTable
import dev.mutwakil.androidide.xml.widgets.WidgetTable
import org.eclipse.lemminx.dom.DOMDocument

/**
 * Completes tags from
 *
 * @author Akash Yadav
 */
class QualifiedTagCompleter
	internal constructor(
		provider: ICompletionProvider,
		private val lookupFactory: (ModuleProject) -> ClasspathLookup = ::classpathLookupOf,
	) : LayoutTagCompletionProvider(provider) {
		override fun doComplete(
			params: CompletionParams,
			pathData: ResourcePathData,
			document: DOMDocument,
			type: NodeType,
			prefix: String,
		): CompletionResult {
			val result = mutableListOf<CompletionItem>()
			val (widgets, module) = doLookup()
			var fqn = prefix
			if (prefix.endsWith('.')) {
				fqn = fqn.substringBeforeLast('.')
			}

			widgets.getNode(name = fqn, createIfNotPresent = false)?.children?.values?.forEach {
				val qualifiedName = "$fqn.${it.name}"
				val match = match(it.name, qualifiedName, prefix)
				result.add(createTagCompletionItem(it.name, qualifiedName, match))
			}

			addFromLookup(lookupFactory(module), fqn, prefix, result)
			addFromTrie(module.compileJavaSourceClasses, fqn, prefix, result)

			// A package can have Java sources, Kotlin sources and classpath classes at once.
			return CompletionResult(result.distinctBy { it.detail })
		}

		private fun addFromLookup(
			lookup: ClasspathLookup,
			fqn: String,
			prefix: String,
			result: MutableList<CompletionItem>,
		) {
			val packageName = if (lookup.isPackage(fqn) || lookup.isClass(fqn)) fqn else fqn.substringBeforeLast('.')

			lookup.children(packageName).forEach {
				val match = match(it.name, it.qualifiedName, prefix)
				if (match == NO_MATCH) {
					return@forEach
				}

				result.add(createTagCompletionItem(it.name, it.qualifiedName, match))
			}
		}

		private fun addFromTrie(
			trie: ClassTrie,
			fqn: String,
			prefix: String,
			result: MutableList<CompletionItem>,
		) {
			val node = trie.findNode(fqn) ?: trie.findNode(fqn.substringBeforeLast('.')) ?: return
			node.children.values.forEach {
				val match = match(it.name, it.qualifiedName, prefix)
				if (match == NO_MATCH) {
					return@forEach
				}

				result.add(createTagCompletionItem(it.name, it.qualifiedName, match))
			}
		}

		private fun doLookup(): Pair<DefaultWidgetTable, ModuleProject> {
			val widgets =
				Lookup.getDefault().lookup(WidgetTable.COMPLETION_LOOKUP_KEY)
					?: throw IllegalStateException("No widget table provided")
			val module =
				Lookup.getDefault().lookup(ModuleProject.COMPLETION_MODULE_KEY)
					?: throw IllegalStateException("No module project provided")
			return widgets as DefaultWidgetTable to module
		}
	}
