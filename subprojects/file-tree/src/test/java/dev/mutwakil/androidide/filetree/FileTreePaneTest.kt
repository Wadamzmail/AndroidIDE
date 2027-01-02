package dev.mutwakil.androidide.filetree

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileTreePaneTest {
	private lateinit var pane: FileTreePane

	private val rows: RecyclerView
		get() = pane.list.getChildAt(0) as RecyclerView

	@Before
	fun setUp() {
		val activity = Robolectric.setupActivity(Activity::class.java)
		activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight)
		pane = FileTreePane(activity)
	}

	private fun row(
		name: String,
		depth: Int = 0,
		note: String? = null,
		isExpandable: Boolean = false,
	) = FileTreeRow(FileTreeNode(name, name, FileIcons.of(name), File(name), note, isExpandable = isExpandable), depth, isExpanded = false)

	private fun show(vararg shown: FileTreeRow) {
		var isShown = false
		pane.showRows(shown.asList()) { isShown = true }
		// The list compares the rows in the background
		val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (!isShown) {
			check(System.nanoTime() < end) { "Waited for too long" }
			shadowOf(Looper.getMainLooper()).idle()
			Thread.sleep(5)
		}
		pane.measure(MeasureSpec.makeMeasureSpec(WIDTH, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
		pane.layout(0, 0, WIDTH, 800)
	}

	private fun viewOf(position: Int) = rows.findViewHolderForAdapterPosition(position)!!.itemView

	@Test
	fun `rows that are too wide can be scrolled to, also if they are deep in the tree`() {
		show(row("a.txt"))
		assertThat(rows.width).isEqualTo(WIDTH)
		assertThat(viewOf(0).width).isEqualTo(WIDTH - rows.paddingLeft - rows.paddingRight)

		show(row("a.txt"), row("name".repeat(60), depth = 9, note = "debug"))
		assertThat(rows.width).isGreaterThan(WIDTH)
		for (id in listOf(R.id.name, R.id.note)) {
			val text = viewOf(1).findViewById<TextView>(id)
			assertThat(text.layout.getEllipsisCount(0)).isEqualTo(0)
			assertThat(text.layout.getLineWidth(0)).isAtMost(text.width.toFloat())
		}
	}

	@Test
	fun `from right to left the beginning of the rows stays in view when they get wider`() {
		pane.layoutDirection = View.LAYOUT_DIRECTION_RTL
		show(row("a.txt"))
		show(row("a.txt"), row("name".repeat(60)))

		assertThat(pane.list.scrollX).isEqualTo(rows.width - WIDTH)
	}

	@Test
	fun `a file with a color gets its own back`() {
		fun colors() = List(2) { viewOf(it).findViewById<TextView>(R.id.name).currentTextColor }
		show(row("a.txt"), row("b.txt"))
		val (_, own) = colors()

		pane.list.showColors(mapOf(File("a.txt") to 0xFF00FF00.toInt()))
		show(row("a.txt"), row("b.txt"))
		assertThat(colors()).containsExactly(0xFF00FF00.toInt(), own).inOrder()

		pane.list.showColors(emptyMap())
		show(row("a.txt"), row("b.txt"))
		assertThat(colors()).containsExactly(own, own)
	}

	@Test
	fun `only one row is selected`() {
		show(row("a.txt"), row("b.txt"))
		pane.list.select("a.txt")
		pane.list.select("b.txt")
		show(row("a.txt"), row("b.txt"))

		assertThat(viewOf(0).isActivated).isFalse()
		assertThat(viewOf(1).isActivated).isTrue()
	}

	@Test
	fun `a click gives the node of the row`() {
		val clicked = mutableListOf<String>()
		pane.list.onClick = { clicked += it.name }
		pane.list.onLongClick = { clicked += "long ${it.name}" }
		show(row("a.txt"), row("b.txt"))

		viewOf(1).performClick()
		viewOf(0).performLongClick()

		assertThat(clicked).containsExactly("b.txt", "long a.txt").inOrder()
	}

	@Test
	fun `a directory that is loading shows it in place of its arrow`() {
		show(row("a", isExpandable = true), row("b", isExpandable = true))
		fun isArrowShown(position: Int) = viewOf(position).findViewById<View>(R.id.chevron).isVisible

		pane.showLoading(setOf("b"))
		show(row("a", isExpandable = true), row("b", isExpandable = true))
		assertThat(listOf(isArrowShown(0), isArrowShown(1))).containsExactly(true, false).inOrder()

		pane.showLoading(emptySet())
		show(row("a", isExpandable = true), row("b", isExpandable = true))
		assertThat(listOf(isArrowShown(0), isArrowShown(1))).containsExactly(true, true).inOrder()
	}

	private companion object {
		const val WIDTH = 480
	}
}
