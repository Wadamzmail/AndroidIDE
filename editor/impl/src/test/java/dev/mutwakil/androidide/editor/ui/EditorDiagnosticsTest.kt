package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class EditorDiagnosticsTest {
	private lateinit var editor: IDEEditor

	/** The ranges the editor draws. */
	private val drawn get() = editor.diagnostics?.regions.orEmpty().map { it.startIndex to it.endIndex }

	@Before
	fun setup() {
		editor = IDEEditor(Robolectric.buildActivity(Activity::class.java).setup().get())
		editor.setText("val a = b")
		editor.awaitLayout()
		editor.setDiagnostics(listOf(DiagnosticRegion(8, 9, DiagnosticRegion.SEVERITY_ERROR)))
	}

	@After
	fun release() = editor.release()

	@Test
	fun `they move with the text`() {
		assertThat(drawn).containsExactly(8 to 9)
		editor.text.insert(0, 0, "  ")
		assertThat(drawn).containsExactly(10 to 11)
		editor.text.delete(0, 0, 0, 1)
		assertThat(drawn).containsExactly(9 to 10)
	}

	@Test
	fun `they go with their text`() {
		editor.text.delete(0, 8, 0, 9)
		assertThat(drawn).isEmpty()
	}

	@Test
	fun `new ones replace the old, and new text removes them`() {
		editor.setDiagnostics(listOf(DiagnosticRegion(4, 5, DiagnosticRegion.SEVERITY_ERROR)))
		assertThat(drawn).containsExactly(4 to 5)
		editor.setText("other")
		editor.invalidateDiagnostics()
		assertThat(drawn).isEmpty()
	}
}
