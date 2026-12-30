package dev.mutwakil.androidide.editor.schemes

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.utils.Environment
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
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

	@Test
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
			reload.join(1_000)
			writer.write(EMPTY_SCHEME)
			writer.close()
			read.join()
			reload.join()
		}

		assertThat(IDEColorSchemeProvider.getColorSchemeForType(null)?.version).isEqualTo(2)
	}

	private companion object {
		const val EMPTY_SCHEME = """{ "definitions": {}, "editor": {}, "languages": [] }"""
	}
}
