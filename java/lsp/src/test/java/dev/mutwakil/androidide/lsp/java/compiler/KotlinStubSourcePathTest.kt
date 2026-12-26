package dev.mutwakil.androidide.lsp.java.compiler

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class KotlinStubSourcePathTest {
	@get:Rule
	val folder = TemporaryFolder()

	private lateinit var app: File
	private lateinit var lib: File
	private lateinit var stubs: KotlinStubSourcePath

	@Before
	fun setup() {
		// Neither exists yet, as in a project whose stubs were never generated.
		app = File(folder.root, "app")
		lib = File(folder.root, "lib")
		stubs = KotlinStubSourcePath(listOf(app.toPath(), lib.toPath()))
	}

	private fun File.stub(path: String) = File(this, path).apply { parentFile!!.mkdirs() }.also { it.writeText("") }.toPath()

	@Test
	fun `directories created later are found`() {
		assertThat(stubs.find("a.One")).isNull()
		assertThat(stubs.list("a", recurse = false)).isEmpty()
		val one = app.stub("a/One.java")
		assertThat(stubs.find("a.One")).isEqualTo(one)
		assertThat(stubs.list("a", recurse = false)).containsExactly(one)
	}

	@Test
	fun `a package lists every root but not its subpackages`() {
		val one = app.stub("a/One.java")
		val two = lib.stub("a/Two.java")
		val deep = lib.stub("a/b/Deep.java")
		app.stub("a/.stub1.tmp")
		assertThat(stubs.list("a", recurse = false)).containsExactly(one, two)
		assertThat(stubs.list("a", recurse = true)).containsExactly(one, two, deep)
	}

	@Test
	fun `class names follow an invalidation`() {
		app.stub("a/One.java")
		assertThat(stubs.classes().allClassNames()).containsExactly("a.One")
		app.stub("Default.java")
		assertThat(stubs.classes().allClassNames()).containsExactly("a.One")
		stubs.invalidate()
		assertThat(stubs.classes().allClassNames()).containsExactly("a.One", "Default")
	}

	@Test
	fun `a read in progress cannot undo an invalidation`() {
		repeat(50) { app.stub("p$it/Existing.java") }
		val isDone = AtomicBoolean()
		val reader = thread { while (!isDone.get()) stubs.classes() }
		try {
			repeat(300) {
				app.stub("a/Added$it.java")
				stubs.invalidate()
				Thread.sleep(1)
				assertThat(stubs.classes().allClassNames()).contains("a.Added$it")
			}
		} finally {
			isDone.set(true)
			reader.join()
		}
	}

	@Test
	fun `a file is named only when it is a stub`() {
		assertThat(stubs.classNameOf(lib.stub("a/b/Deep.java"))).isEqualTo("a.b.Deep")
		assertThat(stubs.classNameOf(File(folder.root, "library/a/One.java").toPath())).isNull()
	}
}
