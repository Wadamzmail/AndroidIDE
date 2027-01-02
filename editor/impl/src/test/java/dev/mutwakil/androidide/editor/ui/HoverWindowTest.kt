package dev.mutwakil.androidide.editor.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.blankj.utilcode.util.Utils
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.app.BaseApplication
import dev.mutwakil.androidide.editor.ui.hover.CodeHighlighter
import dev.mutwakil.androidide.editor.ui.hover.HoverContentView
import dev.mutwakil.androidide.editor.ui.hover.HoverWindow
import dev.mutwakil.androidide.lsp.api.ILanguageServer
import dev.mutwakil.androidide.lsp.models.Documentation
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.lsp.models.SectionKind
import dev.mutwakil.androidide.models.Position
import io.github.rosemoe.sora.event.ClickEvent
import io.github.rosemoe.sora.event.EditorMotionEvent
import io.github.rosemoe.sora.event.HoverEvent
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import dev.mutwakil.androidide.resources.R as ResourcesR

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class, qualifiers = "w411dp-h891dp-xhdpi")
class HoverWindowTest {
	private lateinit var activity: Activity
	private lateinit var editor: IDEEditor

	private val hover =
		Hover(
			signature = "suspend fun <T : Any> find(\n    id: Int,\n    fallback: List<T> = ...\n): T?",
			language = "kotlin",
			documentation =
				Documentation(
					"Finds `T` by its **id**.\n\n```kotlin\nval user = store.find<User>(1)\n```\n\n- One\n- Two",
					listOf(
						Documentation.Section(SectionKind.PARAMETERS, listOf("`id` – the key", "`fallback` – what to search when the store has nothing under that key")),
						Documentation.Section(SectionKind.RETURNS, listOf("null when missing")),
					),
				),
			container = "a.b.Store",
		)

	@Before
	fun setUp() {
		// Progress is shown on the top activity, which is tracked from here on.
		Utils.init(RuntimeEnvironment.getApplication())
		activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		activity.setTheme(ResourcesR.style.Theme_AndroidIDE)
		editor = IDEEditor(activity)
		activity.setContentView(editor)
		editor.setText("class A {\n}\n")
		editor.awaitLayout()
	}

	@After
	fun release() = editor.release()

	private fun textsOf(view: View): List<String> = textViewsOf(view).map { it.text.toString() }

	private fun textViewsOf(view: View): List<TextView> =
		when (view) {
			is TextView -> listOf(view)
			is ViewGroup -> (0 until view.childCount).flatMap { textViewsOf(view.getChildAt(it)) }
			else -> emptyList()
		}

	@Test
	fun `everything is shown in Android Studio's order`() {
		val view = HoverContentView(activity, editor.colorScheme, Typeface.MONOSPACE).apply { show(hover) }

		val texts = textsOf(view)
		assertThat(texts.first()).isEqualTo(hover.signature)
		assertThat(texts[1]).startsWith("Finds")
		assertThat(texts.subList(2, 6)).containsAtLeast("Params:", "Returns:", "null when missing").inOrder()
		assertThat(texts.last()).isEqualTo("a.b.Store")
	}

	@Test
	fun `a huge documentation is cut`() {
		val entries = List(5_000) { "`p$it` – " + "x".repeat(100) }
		val huge = Hover("s".repeat(100), "kotlin", Documentation("word ".repeat(2_000), listOf(Documentation.Section(SectionKind.PARAMETERS, entries))), null)
		val view = HoverContentView(activity, editor.colorScheme, Typeface.MONOSPACE).apply { show(huge) }

		assertThat(textsOf(view).sumOf { it.length }).isIn(15_000..20_100)
		assertThat(textsOf(view).last()).endsWith("…")
	}

	@Test
	fun `the code does not show through, though the scheme's background is transparent`() {
		editor.colorScheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, 0x001E1B19)
		val view = HoverContentView(activity, editor.colorScheme, Typeface.MONOSPACE)

		assertThat(Color.alpha((view.background as GradientDrawable).color!!.defaultColor)).isEqualTo(0xFF)
	}

	@Test
	fun `moving the caret closes the window`() {
		val window = HoverWindow(editor)
		window.show(hover, Position(0, 6, 6))
		assertThat(window.isShowing).isTrue()

		editor.setSelection(1, 0)
		shadowOf(Looper.getMainLooper()).idle()

		assertThat(window.isShowing).isFalse()
	}

	@Test
	fun `a tap on the caret closes the window`() {
		val window = HoverWindow(editor)
		window.show(hover, Position(0, 0, 0))

		editor.dispatchEvent(
			ClickEvent(editor, editor.text.indexer.getCharPosition(0, 0), MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, 0f, 0f, 0), null, null, EditorMotionEvent.REGION_TEXT, EditorMotionEvent.IN_BOUND),
		)

		assertThat(window.isShowing).isFalse()
	}

	@Test
	fun `documentation is dismissed once`() {
		connectServer()
		editor.quickDocumentation()
		assertThat(waitUntil { isHoverShowing() }).isTrue()

		assertThat(editor.dismissDocumentation()).isTrue()
		assertThat(isHoverShowing()).isFalse()
		assertThat(editor.dismissDocumentation()).isFalse()
	}

	@Test
	fun `quick documentation asks about the caret's name`() {
		val asked = connectServer()
		editor.setSelection(0, 6)

		editor.quickDocumentation()

		assertThat(waitUntil { asked.isNotEmpty() && isHoverShowing() }).isTrue()
		assertThat(asked.map { it.position.column }).containsExactly(6)
	}

	@Test
	fun `a resting mouse shows the documentation once per name`() {
		val asked = connectServer()

		moveMouseTo(0, 1)
		assertThat(isHoverShowing()).isFalse()
		assertThat(waitUntil { isHoverShowing() }).isTrue()

		moveMouseTo(0, 3)
		assertThat(waitUntil(1_000) { asked.size > 1 }).isFalse()
		assertThat(isHoverShowing()).isTrue()

		moveMouseTo(0, 5)
		assertThat(isHoverShowing()).isFalse()
	}

	@Test
	fun `a small window tells that documentation is fetched, until it is there`() {
		val answer = CompletableDeferred<Hover>()
		connectServer { answer.await() }
		editor.quickDocumentation()

		assertThat(waitUntil { shownTexts() == listOf("Fetching documentation…") }).isTrue()
		val width = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.width
		assertThat(width).isLessThan(editor.width * 3 / 4)

		answer.complete(hover)
		assertThat(waitUntil { isHoverShowing() }).isTrue()
	}

	@Test
	fun `closing the window cancels the request`() {
		var isCancelled = false
		val asked =
			connectServer {
				try {
					awaitCancellation()
				} finally {
					isCancelled = true
				}
			}
		for (close in listOf({ editor.dismissDocumentation() }, { shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.dismiss() }, { editor.setSelection(1, 0) })) {
			isCancelled = false
			asked.clear()
			editor.setSelection(0, 6)
			editor.quickDocumentation()
			assertThat(waitUntil { asked.isNotEmpty() }).isTrue()

			close()

			assertThat(waitUntil { isCancelled }).isTrue()
			assertThat(asked.single().cancelChecker.isCancelled()).isTrue()
			assertThat(shownTexts()).isEmpty()
		}
	}

	@Test
	fun `that there is no documentation stays until it is closed`() {
		connectServer { null }
		editor.quickDocumentation()
		assertThat(waitUntil { shownTexts() == listOf("Documentation not found") }).isTrue()

		assertThat(waitUntil(1_000) { shownTexts().isEmpty() }).isFalse()

		editor.setSelection(1, 0)
		assertThat(shownTexts()).isEmpty()
	}

	@Test
	fun `moving the mouse within the name does not start over`() {
		val answer = CompletableDeferred<Hover>()
		val asked = connectServer { answer.await() }
		moveMouseTo(0, 1)
		assertThat(waitUntil { asked.isNotEmpty() }).isTrue()

		moveMouseTo(0, 3)
		answer.complete(hover)

		assertThat(waitUntil { isHoverShowing() }).isTrue()
		assertThat(asked).hasSize(1)
	}

	@Test
	fun `a server without documentation is not asked`() {
		val asked = connectServer()
		every { editor.languageServer!!.supportsHover } returns false

		editor.quickDocumentation()

		assertThat(waitUntil(500) { asked.isNotEmpty() || editor.isShowingDocumentation }).isFalse()
	}

	@Test
	fun `an answer that comes after the caret moved is not shown`() {
		val answer = CompletableDeferred<Hover>()
		val asked = connectServer { answer.await() }
		editor.quickDocumentation()
		assertThat(waitUntil { asked.isNotEmpty() }).isTrue()

		editor.setSelection(1, 0)
		answer.complete(hover)

		assertThat(waitUntil(1_000) { isHoverShowing() }).isFalse()
	}

	@Test
	fun `an answer about a text that has changed is not shown to the mouse`() {
		val answer = CompletableDeferred<Hover>()
		val asked = connectServer { answer.await() }
		moveMouseTo(0, 1)
		assertThat(waitUntil { asked.isNotEmpty() }).isTrue()

		editor.text.insert(1, 0, " ")
		answer.complete(hover)

		assertThat(waitUntil(1_000) { isHoverShowing() }).isFalse()
	}

	@Test
	fun `links do not open anything`() {
		val linked = Hover("", "", Documentation("[docs](https://a.b)", listOf(Documentation.Section(SectionKind.SEE_ALSO, listOf("[more](https://c.d)")))), null)
		val view = HoverContentView(activity, editor.colorScheme, Typeface.MONOSPACE).apply { show(linked) }

		assertThat(textsOf(view)).containsAtLeast("docs", "more")
		assertThat(textViewsOf(view).mapNotNull { it.movementMethod }).isEmpty()
	}

	private fun hoverOverPopup(action: Int) =
		shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.contentView.dispatchGenericMotionEvent(
			MotionEvent.obtain(0, 0, action, 1f, 1f, 0).apply { source = InputDevice.SOURCE_MOUSE },
		)

	@Test
	fun `a mouse that leaves the editor closes the documentation and stops the search`() {
		var isCancelled = false
		val asked =
			connectServer {
				try {
					awaitCancellation()
				} finally {
					isCancelled = true
				}
			}
		moveMouseTo(0, 1)
		assertThat(waitUntil { asked.isNotEmpty() }).isTrue()

		moveMouseTo(0, 1, MotionEvent.ACTION_HOVER_EXIT)

		assertThat(waitUntil { isCancelled }).isTrue()
		assertThat(editor.isShowingDocumentation).isFalse()
	}

	@Test
	fun `the documentation stays while the mouse is on it`() {
		connectServer()
		moveMouseTo(0, 1)
		assertThat(waitUntil { isHoverShowing() }).isTrue()

		moveMouseTo(0, 1, MotionEvent.ACTION_HOVER_EXIT)
		hoverOverPopup(MotionEvent.ACTION_HOVER_ENTER)
		assertThat(waitUntil(1_000) { !isHoverShowing() }).isFalse()

		hoverOverPopup(MotionEvent.ACTION_HOVER_EXIT)
		assertThat(waitUntil { !editor.isShowingDocumentation }).isTrue()
	}

	@Test
	fun `an edit before the mouse has rested shows nothing`() {
		val asked = connectServer()
		moveMouseTo(0, 1)

		editor.text.insert(1, 0, " ")

		assertThat(waitUntil(1_500) { asked.isNotEmpty() || editor.isShowingDocumentation }).isFalse()
	}

	@Test
	fun `a caret that moves before the mouse has rested shows nothing`() {
		val asked = connectServer()
		moveMouseTo(0, 1)

		editor.setSelection(1, 0)
		editor.setSelection(0, 0)

		assertThat(waitUntil(1_500) { asked.isNotEmpty() || editor.isShowingDocumentation }).isFalse()
	}

	@Test
	fun `the mouse leaves alone what the user opened`() {
		connectServer()
		editor.quickDocumentation()
		assertThat(waitUntil { isHoverShowing() }).isTrue()

		moveMouseTo(0, 5)

		assertThat(isHoverShowing()).isTrue()
	}

	private fun isHoverShowing() = shownTexts().firstOrNull() == hover.signature

	/** What the popup says; empty when there is none. */
	private fun shownTexts(): List<String> {
		if (!editor.isShowingDocumentation) return emptyList()
		return textsOf(shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.contentView)
	}

	private fun connectServer(answer: suspend () -> Hover? = { hover }): MutableList<HoverParams> {
		val asked = CopyOnWriteArrayList<HoverParams>()
		val server = mockk<ILanguageServer>(relaxed = true)
		every { server.supportsHover } returns true
		// A mocked client gives a diagnostic for any place, whose window keeps the documentation away.
		every { server.client } returns null
		coEvery { server.hover(any()) } coAnswers {
			asked += firstArg<HoverParams>()
			answer()
		}
		editor.setFile(File("/tmp/A.java"))
		editor.setLanguageServer(server)
		return asked
	}

	private fun moveMouseTo(
		line: Int,
		column: Int,
		action: Int = MotionEvent.ACTION_HOVER_MOVE,
	) {
		val event = MotionEvent.obtain(0, 0, action, 0f, 0f, 0)
		editor.dispatchEvent(
			HoverEvent(editor, editor.text.indexer.getCharPosition(line, column), event, null, null, EditorMotionEvent.REGION_TEXT, EditorMotionEvent.IN_BOUND),
		)
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun waitUntil(
		timeoutMillis: Long = 5_000,
		condition: () -> Boolean,
	): Boolean {
		val end = System.currentTimeMillis() + timeoutMillis
		while (System.currentTimeMillis() < end) {
			shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
			if (condition()) return true
			Thread.sleep(10)
		}
		return false
	}

	@Test
	fun `the window takes the side with room for it`() {
		assertThat(HoverWindow.placeBeside(100, spaceAbove = 300, spaceBelow = 200)).isEqualTo(HoverWindow.Placement(isBelow = true, 100))
		assertThat(HoverWindow.placeBeside(250, spaceAbove = 300, spaceBelow = 200)).isEqualTo(HoverWindow.Placement(isBelow = false, 250))
		assertThat(HoverWindow.placeBeside(400, spaceAbove = 300, spaceBelow = 200)).isEqualTo(HoverWindow.Placement(isBelow = false, 300))
	}

	@Test
	fun `keywords, names and strings have the theme's colours`() {
		val scheme = EditorColorScheme()
		scheme.setColor(EditorColorScheme.KEYWORD, Color.RED)
		scheme.setColor(EditorColorScheme.FUNCTION_NAME, Color.BLUE)
		scheme.setColor(EditorColorScheme.LITERAL, Color.GREEN)

		fun colored(
			code: String,
			language: String,
		): Map<String, Int> {
			val text = CodeHighlighter(scheme).highlight(code, language) as Spanned
			return text
				.getSpans(0, text.length, ForegroundColorSpan::class.java)
				.associate { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) to it.foregroundColor }
		}

		val kotlin = colored("fun run(data: Int = 5)", "kotlin")
		assertThat(kotlin["fun"]).isEqualTo(Color.RED)
		assertThat(kotlin["run"]).isEqualTo(Color.BLUE)
		assertThat(kotlin["5"]).isEqualTo(Color.GREEN)
		assertThat(colored("static final String A = \"fun\"", "java")["\"fun\""]).isEqualTo(Color.GREEN)
		assertThat(colored("fun run()", "text")).isEmpty()
	}
}
