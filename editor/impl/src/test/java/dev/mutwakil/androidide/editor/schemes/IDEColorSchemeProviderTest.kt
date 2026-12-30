package dev.mutwakil.androidide.editor.schemes

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.utils.Environment
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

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
		IDEColorSchemeProvider.destroy()
		Environment.ANDROIDIDE_UI = previousUi
	}

	private fun install(
		key: String,
		version: Int,
	) {
		val dir = File(folder.root, "editor/schemes/$key").apply { mkdirs() }
		File(dir, "scheme.prop").writeText("scheme.name=$key\nscheme.version=$version\nscheme.file=$key.json\n")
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
}
