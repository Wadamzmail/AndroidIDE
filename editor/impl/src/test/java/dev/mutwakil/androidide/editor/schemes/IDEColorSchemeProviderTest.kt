package dev.mutwakil.androidide.editor.schemes

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import dev.mutwakil.androidide.utils.Environment
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class IDEColorSchemeProviderTest {
	@get:Rule
	val folder = TemporaryFolder()

	private var previousUi: File? = null

	@Before
	fun setUp() {
		previousUi = Environment.ANDROIDIDE_UI
		Environment.ANDROIDIDE_UI = folder.root
		IDEColorSchemeProvider.destroy()
	}

	@After
	fun tearDown() {
		unmockkObject(EditorPreferences)
		IDEColorSchemeProvider.destroy()
		Environment.ANDROIDIDE_UI = previousUi
	}

	private fun install(
		key: String,
		version: Int,
		file: String = "$key.json",
	) {
		val dir = File(folder.root, "editor/schemes/$key").apply { mkdirs() }
		File(dir, "scheme.prop").writeText("scheme.name=$key\nscheme.version=$version\nscheme.file=$file\n")
	}

	private fun versions() = IDEColorSchemeProvider.list().associate { it.key to it.version }

	@Test
	fun `a scheme updated after it was read replaces the old one`() {
		install("a", 1)
		IDEColorSchemeProvider.init()

		install("a", 2)
		IDEColorSchemeProvider.reloadIfUpdated()

		assertThat(versions()).containsExactly("a", 2)
	}

	@Test
	fun `schemes installed after there were none are found`() {
		IDEColorSchemeProvider.init()

		install("a", 1)
		install("a-dark", 1)
		IDEColorSchemeProvider.reloadIfUpdated()

		assertThat(versions()).containsExactly("a", 1)
		assertThat(IDEColorSchemeProvider.list().single().darkVariant?.key).isEqualTo("a-dark")
	}

	@Test
	fun `schemes that did not change are kept`() {
		install("a", 1)
		IDEColorSchemeProvider.init()
		val scheme = IDEColorSchemeProvider.list().single()

		IDEColorSchemeProvider.reloadIfUpdated()

		assertThat(IDEColorSchemeProvider.list().single()).isSameInstanceAs(scheme)
	}

	@Test(timeout = 30_000)
	fun `a scheme that is being read during a reload is not kept`() {
		val key = "a"
		mockkObject(EditorPreferences)
		every { EditorPreferences.colorScheme } returns key
		install(key, 1, file = "old.json")
		val dir = File(folder.root, "editor/schemes/$key")
		// Whoever reads a pipe waits for what is written to it
		val pipe = File(dir, "old.json")
		assertThat(ProcessBuilder("mkfifo", pipe.path).start().waitFor()).isEqualTo(0)
		File(dir, "new.json").writeText(EMPTY_SCHEME)
		IDEColorSchemeProvider.init()

		val read = thread { IDEColorSchemeProvider.getColorSchemeForType(null) }
		pipe.outputStream().bufferedWriter().use { writer ->
			// Opening the pipe waited for the read to begin
			install(key, 2, file = "new.json")
			val reload = thread { IDEColorSchemeProvider.reloadIfUpdated() }
			// It has to wait for the read. Without that, it ends here, and the read keeps the old scheme.
			while (reload.isAlive && !reload.waitsInProvider()) Thread.sleep(1)
			writer.write(EMPTY_SCHEME)
			writer.close()
			read.join()
			reload.join()
		}

		assertThat(IDEColorSchemeProvider.getColorSchemeForType(null)?.version).isEqualTo(2)
	}

	private fun Thread.waitsInProvider() =
		state == Thread.State.BLOCKED && stackTrace.firstOrNull()?.className == IDEColorSchemeProvider::class.java.name

	@Test
	fun `schemes stay when the installed ones cannot be listed`() {
		install("a", 1)
		IDEColorSchemeProvider.init()

		File(folder.root, "editor/schemes").deleteRecursively()
		IDEColorSchemeProvider.reloadIfUpdated()

		assertThat(versions()).containsExactly("a", 1)
	}

	@Test
	fun `a scheme that cannot be read stays when another is updated`() {
		install("a", 1)
		install("b", 1)
		IDEColorSchemeProvider.init()

		install("a", 2)
		File(folder.root, "editor/schemes/b/scheme.prop").delete()
		IDEColorSchemeProvider.reloadIfUpdated()

		assertThat(versions()).containsExactly("a", 2, "b", 1)
	}

	/** What a read that finds the scheme "a" loaded delivers if [change] happens before it does. */
	private fun deliveredAfter(change: () -> Unit): SchemeAndroidIDE? {
		val posted = ArrayDeque<Runnable>()
		val main = Executor { posted.add(it) }.asCoroutineDispatcher()
		var delivered: SchemeAndroidIDE? = null

		IDEColorSchemeProvider.readSchemeAsync(
			RuntimeEnvironment.getApplication(),
			CoroutineScope(main),
			callbackContext = main,
		) { delivered = it }
		change()
		while (posted.isNotEmpty()) posted.removeFirst().run()
		return delivered
	}

	private fun installLoadable(
		key: String,
		version: Int,
	) {
		install(key, version)
		File(folder.root, "editor/schemes/$key/$key.json").writeText(EMPTY_SCHEME)
	}

	private fun useSchemeA() {
		mockkObject(EditorPreferences)
		every { EditorPreferences.colorScheme } returns "a"
	}

	@Test
	fun `a loaded scheme is delivered without a load even if it is replaced before`() {
		useSchemeA()
		installLoadable("a", 1)
		IDEColorSchemeProvider.init()
		val scheme = IDEColorSchemeProvider.getColorSchemeForType(null)

		val delivered = deliveredAfter { IDEColorSchemeProvider.destroy() }

		assertThat(scheme).isNotNull()
		assertThat(delivered).isSameInstanceAs(scheme)
	}

	@Test
	@Config(qualifiers = "night")
	fun `the dark variant that is delivered is the loaded one even if another replaces it before`() {
		useSchemeA()
		installLoadable("a", 1)
		installLoadable("a-dark", 1)
		IDEColorSchemeProvider.init()
		val dark = IDEColorSchemeProvider.getColorSchemeForType(null)?.darkVariant

		val delivered =
			deliveredAfter {
				// The scheme itself cannot be read now, so it stays and gets the new variant
				File(folder.root, "editor/schemes/a/scheme.prop").delete()
				installLoadable("a-dark", 2)
				IDEColorSchemeProvider.reloadIfUpdated()
			}

		assertThat(dark).isNotNull()
		assertThat(delivered).isSameInstanceAs(dark)
	}

	@Test
	fun `the default scheme comes with the app and supports what it falls back for`() {
		// It is also used for the files that the chosen scheme does not support
		val key = EditorPreferences.DEFAULT_COLOR_SCHEME
		for (variant in listOf(key, "$key-dark")) {
			File("src/main/assets/editor/schemes/$variant").copyRecursively(File(folder.root, "editor/schemes/$variant"))
		}
		mockkObject(EditorPreferences)
		every { EditorPreferences.colorScheme } returns key
		IDEColorSchemeProvider.init()

		for (type in listOf("java", "kt", "kts", "xml", "json", "log", "c", "cpp", "h")) {
			val scheme = IDEColorSchemeProvider.getColorSchemeForType(type)
			for (variant in listOf(scheme, scheme?.darkVariant)) {
				assertThat(variant?.languages).containsKey(type)
			}
		}
	}

	@Test
	fun `the default scheme stands in for a chosen one that is missing`() {
		mockkObject(EditorPreferences)
		every { EditorPreferences.colorScheme } returns "gone"
		installLoadable(EditorPreferences.DEFAULT_COLOR_SCHEME, 1)
		IDEColorSchemeProvider.init()

		for (type in listOf(null, "kt")) {
			assertThat(IDEColorSchemeProvider.getColorSchemeForType(type)?.key).isEqualTo(EditorPreferences.DEFAULT_COLOR_SCHEME)
		}
	}

	private companion object {
		const val EMPTY_SCHEME = """{ "definitions": {}, "editor": {}, "languages": [] }"""
	}
}
