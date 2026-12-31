package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguageProvider
import dev.mutwakil.androidide.editor.schemes.IDEColorScheme
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import dev.mutwakil.androidide.utils.Environment
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Files that tree-sitter does not parse have the colors of the scheme around their text too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class IDEEditorSchemeTest {
	@get:Rule
	val folder = TemporaryFolder()

	private var previousUi: File? = null

	@Before
	fun setUp() {
		previousUi = Environment.ANDROIDIDE_UI
		Environment.ANDROIDIDE_UI = folder.root
		for (key in listOf("androidstudio", "androidstudio-dark")) {
			File("src/main/assets/editor/schemes/$key").copyRecursively(File(folder.root, "editor/schemes/$key"))
		}
		IDEColorSchemeProvider.destroy()
		IDEColorSchemeProvider.init()
	}

	@After
	fun tearDown() {
		IDEColorSchemeProvider.destroy()
		Environment.ANDROIDIDE_UI = previousUi
	}

	@Test
	fun `a text file has the light background`() = assertBackground("notes.txt", 0xffffffff)

	@Test
	fun `a Groovy file has the light background`() = assertBackground("build.gradle", 0xffffffff)

	@Test
	@Config(qualifiers = "night")
	fun `a text file has the dark background`() = assertBackground("notes.txt", 0xff1e1f22)

	@Test
	fun `a scheme that arrives after that of a newer request is dropped`() {
		val deliver = mutableListOf<(SchemeAndroidIDE?) -> Unit>()
		mockkObject(IDEColorSchemeProvider)
		every { IDEColorSchemeProvider.readSchemeAsync(any(), any(), any(), any(), capture(deliver)) } just Runs
		val file = folder.newFile("notes.txt")
		val controller = Robolectric.buildActivity(Activity::class.java).setup()
		val editor = IDEEditor(controller.get())
		try {
			val old = SchemeAndroidIDE.newInstance(null)
			val new = SchemeAndroidIDE.newInstance(null)
			editor.setupLanguage(file)
			editor.setupLanguage(file)

			deliver[1](new)
			deliver[0](old)

			assertThat(editor.colorScheme).isSameInstanceAs(new)
		} finally {
			unmockkObject(IDEColorSchemeProvider)
			editor.release()
			controller.destroy()
		}
	}

	@Test
	fun `a language whose editor closes before the scheme is read is destroyed`() {
		mockkObject(IDEColorSchemeProvider, TreeSitterLanguageProvider)
		val language = mockk<TreeSitterLanguage>(relaxed = true)
		every { IDEColorSchemeProvider.readSchemeAsync(any(), any(), any(), any(), any()) } just Runs
		every { TreeSitterLanguageProvider.hasTsLanguage(any()) } returns true
		every { TreeSitterLanguageProvider.forFile(any(), any()) } returns language
		val controller = Robolectric.buildActivity(Activity::class.java).setup()
		val editor = IDEEditor(controller.get())
		try {
			editor.setupLanguage(folder.newFile("Sample.kt"))
			verify(timeout = 5_000) { IDEColorSchemeProvider.readSchemeAsync(any(), any(), "kt", any(), any()) }
			verify(exactly = 0) { language.destroy() }

			editor.release()
			verify(timeout = 5_000) { language.destroy() }
		} finally {
			unmockkObject(IDEColorSchemeProvider, TreeSitterLanguageProvider)
			editor.release()
			controller.destroy()
		}
	}

	private fun assertBackground(
		name: String,
		color: Long,
	) {
		EditorPreferences.colorScheme = "androidstudio"
		val file = folder.newFile(name)
		val controller = Robolectric.buildActivity(Activity::class.java).setup()
		val editor = IDEEditor(controller.get())
		try {
			editor.setupLanguage(file)
			val end = System.currentTimeMillis() + 10_000
			while (editor.colorScheme !is IDEColorScheme && System.currentTimeMillis() < end) {
				shadowOf(Looper.getMainLooper()).idle()
				Thread.sleep(5)
			}

			assertThat(editor.colorScheme.getColor(EditorColorScheme.WHOLE_BACKGROUND)).isEqualTo(color.toInt())
			assertThat(editor.colorScheme.getColor(EditorColorScheme.LINE_NUMBER_BACKGROUND)).isEqualTo(color.toInt())
		} finally {
			editor.release()
			controller.destroy()
		}
	}
}
