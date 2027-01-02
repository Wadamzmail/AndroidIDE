package dev.mutwakil.androidide.git

import android.app.Activity
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.editor.ui.IDEEditor
import io.github.rosemoe.sora.event.SideIconClickEvent
import io.github.rosemoe.sora.lang.styling.line.LineSideIcon
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class EditorGitMarksTest {
	private lateinit var editor: IDEEditor
	private lateinit var marks: EditorGitMarks

	private val text = "a\n<<<<<<< HEAD\nours\n=======\ntheirs\n>>>>>>> stash\nb\n<<<<<<< HEAD\n1\n||||||| base\n0\n=======\n2\n>>>>>>> stash"

	@Before
	fun setUp() {
		editor = IDEEditor(Robolectric.buildActivity(Activity::class.java).setup().get())
		marks = EditorGitMarks(editor, File("A.kt"))
		show(text)
	}

	@After
	fun release() = editor.release()

	private fun show(text: String) {
		editor.setText(text)
		val end = System.currentTimeMillis() + 10_000
		// The lines are measured on another thread, and an edit before that fails inside sora-editor
		while (!editor.isEditable && System.currentTimeMillis() < end) {
			shadowOf(Looper.getMainLooper()).idle()
			Thread.sleep(5)
		}
		shadowOf(Looper.getMainLooper()).idle()
	}

	@Test
	fun `the lines of conflicts are marked, also after an edit`() {
		assertThat(editor.lineMarks.keys).containsExactlyElementsIn((1..5) + (7..13))
		editor.text.insert(0, 0, "x\n")
		assertThat(editor.lineMarks.keys).containsExactlyElementsIn((2..6) + (8..14))
		assertThat(marks.conflicts.map { it.oursLabel to it.theirsLabel }).containsExactly("HEAD" to "stash", "HEAD" to "stash")
	}

	@Test
	fun `a side takes the place of its conflict, and one undo brings the conflict back`() {
		marks.accept(marks.conflicts[0], ours = true, theirs = false)
		assertThat(editor.text.toString()).isEqualTo("a\nours\nb\n" + text.substringAfter("b\n"))
		marks.accept(marks.conflicts[0], ours = false, theirs = true)
		assertThat(editor.text.toString()).isEqualTo("a\nours\nb\n2")
		assertThat(editor.lineMarks).isEmpty()
		editor.undo()
		editor.undo()
		assertThat(editor.text.toString()).isEqualTo(text)
		assertThat(marks.conflicts).hasSize(2)
	}

	@Test
	fun `both sides are taken without the common version`() {
		marks.accept(marks.conflicts[1], ours = true, theirs = true)
		assertThat(editor.text.toString()).endsWith("b\n1\n2")
	}

	@Test
	fun `a conflict that is the whole text can leave nothing`() {
		show("<<<<<<< HEAD\n=======\na\n>>>>>>> B")
		marks.accept(marks.conflicts.single(), ours = true, theirs = false)
		assertThat(editor.text.toString()).isEmpty()
	}

	@Test
	fun `a conflict that changed since it was shown is left alone`() {
		val old = marks.conflicts[0]
		editor.text.insert(0, 0, "x\n")
		marks.accept(old, ours = true, theirs = false)
		assertThat(editor.text.toString()).isEqualTo("x\n$text")
	}

	@Test
	fun `the arrow beside a side takes that side`() {
		val icon = editor.context.getDrawable(android.R.drawable.ic_menu_add)!!
		editor.dispatchEvent(SideIconClickEvent(editor, LineSideIcon(5, icon)))
		assertThat(editor.text.toString()).startsWith("a\ntheirs\nb\n")
	}

	@Test
	fun `the cursor goes through the conflicts`() {
		marks.goToNext()
		assertThat(editor.cursor.leftLine).isEqualTo(1)
		marks.goToNext()
		assertThat(editor.cursor.leftLine).isEqualTo(7)
		assertThat(marks.current).isEqualTo(1)
		marks.goToNext()
		assertThat(editor.cursor.leftLine).isEqualTo(1)
		marks.goToPrevious()
		assertThat(editor.cursor.leftLine).isEqualTo(7)
	}

	@Test
	fun `the lines of a patch are marked`() {
		marks.setFile(File("a.patch"))
		assertThat(editor.lineMarks).isEmpty()
		show("text\n--- a/a\n+++ b/a\n@@ -1,2 +1,2 @@\n a\n-b\n+c")
		assertThat(editor.lineMarks.keys).containsExactly(1, 2, 3, 5, 6)
		assertThat(marks.conflicts).isEmpty()
	}
}
