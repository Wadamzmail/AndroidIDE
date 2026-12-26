package dev.mutwakil.androidide.lsp.java

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.lsp.java.compiler.SourceFileObject
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.projects.api.ModuleProject
import dev.mutwakil.androidide.projects.models.ArtifactScope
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
}
