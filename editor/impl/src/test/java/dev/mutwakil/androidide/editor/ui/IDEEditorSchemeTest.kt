package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.editor.schemes.IDEColorScheme
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.utils.Environment
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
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
