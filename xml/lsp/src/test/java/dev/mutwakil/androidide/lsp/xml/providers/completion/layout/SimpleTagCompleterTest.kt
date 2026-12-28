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

import android.app.Application
import com.android.aaptcompiler.extractPathData
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.indexing.jvm.ModuleClasspathLookup.Child
import dev.mutwakil.androidide.lookup.Lookup
import dev.mutwakil.androidide.lsp.api.ICompletionProvider
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.lsp.models.CompletionResult
import dev.mutwakil.androidide.lsp.xml.utils.XmlUtils.NodeType.TAG
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.xml.internal.widgets.DefaultWidgetTable
import dev.mutwakil.androidide.xml.widgets.WidgetTable
import org.eclipse.lemminx.dom.DOMParser
import org.eclipse.lemminx.uriresolver.URIResolverExtensionManager
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** [SimpleTagCompleter] reads root package/class names from the injected [ClasspathLookup]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SimpleTagCompleterTest {
	@get:Rule
	val temp = TemporaryFolder()

	@Before
	fun setup() {
		Lookup.getDefault().update(WidgetTable.COMPLETION_LOOKUP_KEY, DefaultWidgetTable())
	}

	@Test
	fun `root package names from the lookup are offered`() {
		val fake =
			FakeClasspathLookup(
				childrenByPackage = mapOf("" to listOf(Child("com", "com", isClass = false))),
			)

		val items = complete(fake, prefix = "")

		assertThat(items.map { it.detail }).contains("com")
	}

	@Test
	fun `a package only the index holds is offered`() {
		// Regression: a trie built only from the module's classpath JARs never held this name.
		val fake =
			FakeClasspathLookup(
				childrenByPackage = mapOf("" to listOf(Child("onlyinindex", "onlyinindex", isClass = false))),
			)

		val items = complete(fake, prefix = "")

		assertThat(items.map { it.detail }).contains("onlyinindex")
	}

	@Test
	fun `a package in both the Java sources and the lookup is offered once`() {
		val module = fakeModuleProject()
		val source = File(temp.newFolder("dev", "mutwakil"), "JavaView.java").apply { writeText("package dev.mutwakil;") }
		module.compileJavaSourceClasses.append(source.toPath(), temp.root.toPath())
		val fake =
			FakeClasspathLookup(
				childrenByPackage = mapOf("" to List(2) { Child("dev", "dev", isClass = false) }),
			)

		val items = complete(fake, prefix = "de", module = module)

		assertThat(items.map { it.detail }.count { it == "dev" }).isEqualTo(1)
	}

	private fun complete(
		lookup: ClasspathLookup,
		prefix: String,
		module: ModuleProject = fakeModuleProject(),
	): List<CompletionItem> {
		Lookup.getDefault().update(ModuleProject.COMPLETION_MODULE_KEY, module)

		val provider =
			object : ICompletionProvider {
				override fun complete(params: CompletionParams): CompletionResult = CompletionResult.EMPTY
			}
		val completer = SimpleTagCompleter(provider) { lookup }

		val layoutDir = temp.newFolder("layout")
		val file = File(layoutDir, "test.xml").apply { writeText("<LinearLayout/>") }
		val params = CompletionParams(Position(0, 0, 1), file.toPath(), ICancelChecker.NOOP)
		val pathData = extractPathData(file)
		val document = DOMParser.getInstance().parse("<LinearLayout/>", "test.xml", URIResolverExtensionManager())

		return completer.complete(params, pathData, document, TAG, prefix).items
	}
}
