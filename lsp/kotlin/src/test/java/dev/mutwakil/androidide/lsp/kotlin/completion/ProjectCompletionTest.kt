package dev.mutwakil.androidide.lsp.kotlin.completion

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.indexing.jvm.JvmClassInfo
import dev.mutwakil.androidide.indexing.jvm.JvmFunctionInfo
import dev.mutwakil.androidide.indexing.jvm.JvmSourceLanguage
import dev.mutwakil.androidide.indexing.jvm.JvmSymbol
import dev.mutwakil.androidide.indexing.jvm.JvmSymbolKind
import dev.mutwakil.androidide.indexing.jvm.KotlinFunctionInfo
import dev.mutwakil.androidide.lsp.kotlin.actions.AddImportAction
import dev.mutwakil.androidide.lsp.kotlin.actions.ImportCandidates
import dev.mutwakil.androidide.lsp.kotlin.compiler.KotlinModuleLayout
import dev.mutwakil.androidide.lsp.kotlin.fixtures.KtLspTest
import dev.mutwakil.androidide.lsp.kotlin.fixtures.variantLayout
import dev.mutwakil.androidide.lsp.kotlin.utils.insertImport
import dev.mutwakil.androidide.lsp.models.ClassCompletionData
import dev.mutwakil.androidide.lsp.models.CompletionItem
import dev.mutwakil.androidide.lsp.models.CompletionItemKind
import dev.mutwakil.androidide.lsp.models.CompletionParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.FileManager
import dev.mutwakil.androidide.projects.ProjectManagerImpl
import dev.mutwakil.androidide.projects.api.ModuleProject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.pathString
import kotlin.io.path.writeText

/** Runs whole completion requests in a synced project that mixes Java and Kotlin sources. */
class ProjectCompletionTest : KtLspTest() {
	override val enableParserEventSystem = true

	private lateinit var root: Path
	private lateinit var use: Path

	override fun layout(baseDir: Path): KotlinModuleLayout {
		root = baseDir.resolve("src/main/kotlin")
		use = write("app/Use.kt", "package app\n")
		write("widgets/JavaWidget.java", "package widgets;\npublic class JavaWidget { public static int COUNT; }")
		write("widgets/JavaWidgetListener.java", "package widgets;\npublic interface JavaWidgetListener { }")
		write("widgets/JavaWidgetHidden.java", "package widgets;\nclass JavaWidgetHidden { }")
		write("widgets/deep/JavaDeep.java", "package widgets.deep;\npublic enum JavaDeep { A }")
		write("app/JavaNeighbor.java", "package app;\npublic class JavaNeighbor { }")
		write("app/JavaNeighborPrivate.java", "package app;\nclass JavaNeighborPrivate { }")
		write("texts/Texts.kt", "package texts\nfun String.shoutLoudly() = this\nfun String?.shoutMaybe() = this\n")
		write("app/Extensions.kt", "package app\nobject Extensions { fun String.shoutObject() = this }\n")
		return variantLayout(baseDir, listOf("debug"), selected = "debug")
	}

	@After
	fun tearDown() {
		FileManager.onDocumentClose(DocumentCloseEvent(use))
		ProjectManagerImpl.getInstance().workspace = null
	}

	private fun write(
		path: String,
		text: String,
	): Path = root.resolve(path).also { it.createParentDirectories().writeText(text) }

	/** The items offered at the `|` of [text] in a file of package `app`. */
	private fun complete(text: String): List<CompletionItem> {
		val offset = text.indexOf('|')
		val source = text.removeRange(offset, offset + 1)
		use.writeText(source)
		FileManager.onDocumentOpen(DocumentOpenEvent(use, source, 1))
		val typed = source.substring(0, offset).takeLastWhile(Character::isJavaIdentifierPart)
		val params = CompletionParams(Position(0, 0, offset), use, ICancelChecker.NOOP).apply { prefix = typed }
		return context(env) { doComplete(params) }.items
	}

	private fun List<CompletionItem>.named(name: String) = filter { it.ideLabel == name }

	private fun ImportCandidates.names() = (this as ImportCandidates.Found).edits.keys

	private fun List<CompletionItem>.labels() = map { it.ideLabel }

	private fun extension(
		name: String,
		receiver: String,
	) = JvmSymbol(
		key = "$name@kotlin.String()",
		sourceId = root.resolve("texts/Texts.kt").pathString,
		name = "texts/$name",
		shortName = name,
		packageName = "texts",
		kind = JvmSymbolKind.EXTENSION_FUNCTION,
		language = JvmSourceLanguage.KOTLIN,
		data = JvmFunctionInfo(kotlin = KotlinFunctionInfo(receiverTypeName = "kotlin/String", receiverTypeDisplayName = receiver)),
	)

	private fun indexExtensions() =
		runBlocking {
			env.ktSymbolIndex.sourceIndex.insert(extension("shoutLoudly", "String"))
			env.ktSymbolIndex.sourceIndex.insert(extension("shoutMaybe", "String?"))
		}

	@Test
	fun `a Java source class of another package is offered with its import`() {
		val items = complete("package app\n\nfun f() { JavaWid| }\n")

		val widget = items.named("JavaWidget").single()
		assertThat(widget.detail).isEqualTo("widgets.JavaWidget")
		assertThat(widget.completionKind).isEqualTo(CompletionItemKind.CLASS)
		assertThat(items.named("JavaWidgetListener").single().completionKind).isEqualTo(CompletionItemKind.INTERFACE)
		assertThat(widget.additionalEditHandler).isInstanceOf(KotlinAutoImportEditHandler::class.java)
		// A new file: the index worker may still hold the PSI of what `use` held before.
		val edits = insertImport(createSourceFile("app/Unread.kt", "package app\n"), (widget.data as ClassCompletionData).className)
		assertThat(edits.single().newText.trim()).isEqualTo("import widgets.JavaWidget")
	}

	@Test
	fun `a Java source class of the same package is offered once and without an import`() {
		val items = complete("package app\n\nfun f() { JavaNeigh| }\n")

		for (name in listOf("JavaNeighbor", "JavaNeighborPrivate")) {
			assertThat(items.named(name).single().additionalEditHandler).isNotInstanceOf(KotlinAutoImportEditHandler::class.java)
		}
	}

	@Test
	fun `a Java class of the same package is not offered when an import takes its name`() {
		write("other/JavaNeighbor.java", "package other;\npublic class JavaNeighbor { }")
		ProjectManagerImpl.getInstance().workspace!!.subProjects.filterIsInstance<ModuleProject>().forEach { it.indexSources() }

		val items = complete("package app\n\nimport other.JavaNeighbor\n\nfun f() { JavaNeigh| }\n").named("JavaNeighbor")

		assertThat(items.map { (it.data as ClassCompletionData).className }).containsExactly("other.JavaNeighbor")
	}

	@Test
	fun `a package-private Java class is not offered`() {
		assertThat(complete("package app\n\nfun f() { JavaWidgetH| }\n").labels()).doesNotContain("JavaWidgetHidden")
	}

	@Test
	fun `a class that is already imported is offered once`() {
		assertThat(complete("package app\n\nimport widgets.JavaWidget\n\nfun f() { JavaWid| }\n").named("JavaWidget")).hasSize(1)
	}

	@Test
	fun `Java sources are offered while typing an import`() {
		assertThat(complete("package app\n\nimport widg|\n").labels()).contains("widgets")
		val inPackage = complete("package app\n\nimport widgets.|\n").labels()
		assertThat(inPackage).containsAtLeast("deep", "JavaWidget", "JavaWidgetListener")
		assertThat(inPackage).doesNotContain("JavaWidgetHidden")
		assertThat(complete("package app\n\nimport widgets.deep.Ja|\n").labels()).contains("JavaDeep")
	}

	@Test
	fun `the import action finds a Java source class`() {
		complete("package app\n\nfun f() { JavaWidget| }\n")

		val action = AddImportAction()

		assertThat(action.computeImportCandidates(env, use, "JavaWidget").names()).containsExactly("widgets.JavaWidget")
		assertThat(action.computeImportCandidates(env, use, "JavaWidgetHidden").names()).isEmpty()
	}

	@Test
	fun `an unimported extension is offered once for its receiver`() {
		indexExtensions()
		assertThat(complete("package app\n\nfun f(s: String) = s.shout|\n").labels()).containsExactly("shoutLoudly", "shoutMaybe")
		assertThat(complete("package app\n\nfun f(s: Int) = s.shout|\n").labels()).isEmpty()
	}

	@Test
	fun `an object member of the same package is offered with its import`() {
		runBlocking {
			env.ktSymbolIndex.sourceIndex.insert(
				JvmSymbol(
					key = "app/Extensions",
					sourceId = root.resolve("app/Extensions.kt").pathString,
					name = "app/Extensions",
					shortName = "Extensions",
					packageName = "app",
					kind = JvmSymbolKind.OBJECT,
					language = JvmSourceLanguage.KOTLIN,
					data = JvmClassInfo(),
				),
			)
			env.ktSymbolIndex.sourceIndex.insert(
				extension("shoutObject", "String").copy(
					key = "shoutObject@app.Extensions",
					sourceId = root.resolve("app/Extensions.kt").pathString,
					name = "app/Extensions.shoutObject",
					packageName = "app",
					data =
						JvmFunctionInfo(
							containingClassName = "app/Extensions",
							kotlin = KotlinFunctionInfo(receiverTypeName = "kotlin/String", receiverTypeDisplayName = "String"),
						),
				),
			)
		}

		val item = complete("package app\n\nfun f(s: String) = s.shoutObj|\n").named("shoutObject").single()

		assertThat(item.additionalEditHandler).isInstanceOf(KotlinAutoImportEditHandler::class.java)
	}

	@Test
	fun `an extension on a non-null type needs a safe call on a nullable receiver`() {
		indexExtensions()
		assertThat(complete("package app\n\nfun f(s: String?) = s.shout|\n").labels()).containsExactly("shoutMaybe")
		assertThat(complete("package app\n\nfun f(s: String?) = s?.shout|\n").labels()).containsExactly("shoutLoudly", "shoutMaybe")
	}

	@Test
	fun `an imported extension is offered on a safe call`() {
		indexExtensions()
		val text = "package app\n\nimport texts.shoutLoudly\n\nfun f(s: String?) = s?.shoutL|\n"
		assertThat(complete(text).named("shoutLoudly")).hasSize(1)
	}

	@Test
	fun `a package with no class the file can use is not offered in an import`() {
		write("secret/JavaSecret.java", "package secret;\nclass JavaSecret { }")
		write("secrets/open/JavaOpen.java", "package secrets.open;\npublic class JavaOpen { }")
		ProjectManagerImpl
			.getInstance()
			.workspace!!
			.subProjects
			.filterIsInstance<ModuleProject>()
			.forEach { it.indexSources() }

		assertThat(complete("package app\n\nimport secre|\n").labels()).containsExactly("secrets")
	}

	@Test
	fun `the import action offers every Java class of a name, however many there are`() {
		val names = (1..JAVA_SOURCE_CLASS_LIMIT + 10).map { "many.p$it.Common" }
		for (name in names) {
			write(name.replace('.', '/') + ".java", "package ${name.substringBeforeLast('.')};\npublic class Common { }")
		}
		ProjectManagerImpl.getInstance().workspace!!.subProjects.filterIsInstance<ModuleProject>().forEach { it.indexSources() }
		complete("package app\n\nfun f() { Common| }\n")

		assertThat(AddImportAction().computeImportCandidates(env, use, "Common").names()).containsExactlyElementsIn(names)
	}

	@Test
	fun `a class a star import already covers is offered once and without an import`() {
		val items = complete("package app\n\nimport widgets.*\n\nfun f() { JavaWid| }\n")

		assertThat(items.named("JavaWidget").single().additionalEditHandler).isNotInstanceOf(KotlinAutoImportEditHandler::class.java)
	}

	@Test
	fun `a nested class chosen after its outer class is not imported`() {
		val items = complete("package app\n\nclass Outer { class Inner }\n\nfun f() { Outer.Inn| }\n")

		assertThat(items.named("Inner").single().additionalEditHandler).isNotInstanceOf(KotlinAutoImportEditHandler::class.java)
	}

	@Test
	fun `a class behind a star import is imported when another class takes its name`() {
		val own = complete("package app\n\nimport widgets.*\n\nclass JavaWidget\n\nfun f() { JavaWid| }\n").named("JavaWidget")

		val needImport = own.associate { (it.data as ClassCompletionData).className to (it.additionalEditHandler is KotlinAutoImportEditHandler) }
		assertThat(needImport).containsExactly("app.JavaWidget", false, "widgets.JavaWidget", true)
	}

	@Test
	fun `a package name written in code is completed`() {
		assertThat(complete("package app\n\nfun f() { widg| }\n").labels()).contains("widgets")
		val inPackage = complete("package app\n\nfun f() { widgets.| }\n").labels()
		assertThat(inPackage).containsAtLeast("deep", "JavaWidget", "JavaWidgetListener")
		assertThat(inPackage).doesNotContain("JavaWidgetHidden")
		val nested = complete("package app\n\nfun f() { widgets.deep.Ja| }\n").named("JavaDeep")
		assertThat(nested.single().additionalEditHandler).isNotInstanceOf(KotlinAutoImportEditHandler::class.java)
	}

	@Test
	fun `a qualified type is completed`() {
		assertThat(complete("package app\n\nval a: widgets.JavaW| = TODO()\n").labels())
			.containsAtLeast("JavaWidget", "JavaWidgetListener")
		assertThat(complete("package app\n\nfun f(a: widgets.de|) {}\n").labels()).contains("deep")
		assertThat(complete("package app\n\nclass Outer { class Inner }\n\nfun f(a: Outer.Inn|) {}\n").labels())
			.containsExactly("Inner")
	}
}
