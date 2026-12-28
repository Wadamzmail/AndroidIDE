package dev.mutwakil.androidide.lsp.java

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.java.compiler.SourceFileObject
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinition
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinitionFinder
import dev.mutwakil.androidide.lsp.models.DefinitionParams
import dev.mutwakil.androidide.lsp.models.JavaDeclaration
import dev.mutwakil.androidide.models.Location
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.projects.models.ArtifactScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** Compiles Java against Kotlin stubs through the project's real compilers and file managers. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.DEFAULT_VALUE_STRING)
class KotlinStubsIntegrationTest {
	private lateinit var app: ModuleProject
	private lateinit var lib: ModuleProject

	@Before
	fun setup() {
		JavaLSPTest.setup()
		val workspace = IProjectManager.getInstance().workspace!!
		app = workspace.findByPath(":app") as ModuleProject
		lib = app.getCompileModuleProjects().first()
		deleteStubs()
	}

	@After
	fun deleteStubs() {
		for (module in listOf(app, lib)) File(module.projectDirPath, ".idea/completion").deleteRecursively()
		JavaLSPTest.server.onKotlinStubsChanged(listOf(app, lib))
	}

	private fun ModuleProject.writeStub(
		name: String,
		body: String,
		scope: ArtifactScope = ArtifactScope.Main,
	): File =
		File(getJavaStubsSourceDir(scope), "stubs/$name.java").apply {
			parentFile!!.mkdirs()
			writeText("package stubs;\npublic class $name { $body }")
			JavaLSPTest.server.onKotlinStubsChanged(listOf(this@writeStub))
		}

	/** The codes of the errors in a main source of `:app` whose method body is [code]. */
	private fun errors(
		code: String,
		scope: ArtifactScope = ArtifactScope.Main,
	): List<String> {
		// Any existing file will do; only the text given here is compiled.
		val file =
			app.compileJavaSourceClasses
				.allSources()
				.first()
				.file
		val source = SourceFileObject(file, "package com.itsaky.test.app;\nclass UsesKotlin { void f() { $code } }", Instant.now())
		return JavaCompilerProvider.getInstance().forModule(app, scope).compile(listOf(source)).get { task ->
			task.diagnostics.filter { it.kind == jdkx.tools.Diagnostic.Kind.ERROR }.map { it.code }
		}
	}

	@Test
	fun `a stub that is added, changed and deleted is seen each time`() {
		assertThat(errors("new stubs.User().getName();")).isNotEmpty()

		val stub = app.writeStub("User", "public String getName() { throw null; }")
		assertThat(errors("new stubs.User().getName();")).isEmpty()

		app.writeStub("User", "public String getTitle() { throw null; }")
		assertThat(errors("new stubs.User().getName();")).isNotEmpty()
		assertThat(errors("new stubs.User().getTitle();")).isEmpty()

		stub.delete()
		JavaLSPTest.server.onKotlinStubsChanged(listOf(app))
		assertThat(errors("new stubs.User().getTitle();")).isNotEmpty()
	}

	@Test
	fun `a dependency's stubs are visible, and its changes reach the dependent module`() {
		lib.writeStub("Shared", "public int a() { throw null; }")
		assertThat(errors("new stubs.Shared().a();")).isEmpty()
		lib.writeStub("Shared", "public int b() { throw null; }")
		assertThat(errors("new stubs.Shared().a();")).isNotEmpty()
	}

	@Test
	fun `main code does not see a test's stubs`() {
		app.writeStub("Fixture", "", ArtifactScope.UNIT_TEST)
		assertThat(errors("new stubs.Fixture();")).isNotEmpty()
		assertThat(errors("new stubs.Fixture();", ArtifactScope.UNIT_TEST)).isEmpty()
	}

	@Test
	fun `a request that has compiled but not read the result survives a stub change`() {
		val file =
			app.compileJavaSourceClasses
				.allSources()
				.first()
				.file
		val source = SourceFileObject(file, "package com.itsaky.test.app;\nclass UsesKotlin { }", Instant.now())
		val compiler = JavaCompilerProvider.get(app)
		val compiled = compiler.compile(listOf(source))
		app.writeStub("Added", "")
		assertThat(compiled.get { it.task.context }).isNotNull()
		assertThat(JavaCompilerProvider.get(app)).isNotSameInstanceAs(compiler)
	}

	@Test
	fun `a stubbed class is offered by name for completion and import`() {
		app.writeStub("ZebraFromKotlin", "")
		val compiler = JavaCompilerProvider.get(app)
		assertThat(compiler.findTypeNamesMatching("ZebraFrom", 10)).containsExactly("stubs.ZebraFromKotlin")
		assertThat(compiler.findImportableQualifiedNames("ZebraFromKotlin", "a")).containsExactly("stubs.ZebraFromKotlin")
		assertThat(
			compiler.kotlinStubs
				.classes()
				.findNode("stubs")!!
				.children.keys,
		).containsExactly("ZebraFromKotlin")
	}

	/** What the Kotlin side is asked for when the definition at the `|` of a method body is requested. */
	private fun kotlinDefinition(marked: String): KotlinDefinition? {
		// The list holds the sources of the modules `:app` depends on too.
		val sibling =
			app.compileJavaSourceClasses
				.allSources()
				.map { it.file }
				.first { it.startsWith(app.projectDirPath) }
		val file = sibling.resolveSibling("UsesKotlin.java").toFile()
		val source = "package com.itsaky.test.app;\nclass UsesKotlin {\nvoid f() { $marked }\n}"
		val column = source.lines()[2].indexOf('|')
		var asked: KotlinDefinition? = null
		val answer = Location(File("User.kt").toPath(), Range.pointRange(0, 0))
		file.writeText(source.replace("|", ""))
		val server = JavaLSPTest.server
		try {
			server.kotlinDefinitionFinder =
				KotlinDefinitionFinder { definition, _, _ ->
					asked = definition
					answer
				}
			val params = DefinitionParams(file.toPath(), Position(2, column), ICancelChecker.NOOP)
			val result = runBlocking { server.findDefinition(params) }
			if (asked != null) assertThat(result.locations).containsExactly(answer)
			return asked
		} finally {
			server.kotlinDefinitionFinder = null
			file.delete()
		}
	}

	@Test
	fun `a definition in a stub is asked of Kotlin, naming the member`() {
		val stub =
			app.writeStub(
				"User",
				"""
				public static final int LIMIT = 1;
				public User(int id) {}
				public <T> void put(T key, java.util.List<String> all, int[] ids, String... rest) {}
				public static class Address {}
				""",
			)

		fun assertAsked(
			code: String,
			classes: List<String>,
			member: String? = null,
			parameters: List<String>? = null,
		) = assertThat(kotlinDefinition(code)).isEqualTo(KotlinDefinition(stub.toPath(), JavaDeclaration(classes, member, parameters)))

		assertAsked("int i = stubs.User.LI|MIT;", listOf("User"), "LIMIT")
		assertAsked("stubs.User u = null; u.pu|t(1, null, null);", listOf("User"), "put", listOf("T", "java.util.List", "int[]", "java.lang.String[]"))
		assertAsked("stubs.User u = null; u.pu|t(1);", listOf("User"), "put")
		assertAsked("stubs.User u = null; u.miss|ing();", listOf("User"), "missing")
		assertAsked("stubs.User.Addr|ess a = null;", listOf("User", "Address"))
		assertThat(kotlinDefinition("int local = 1; int b = loc|al;")).isNull()
	}
}
