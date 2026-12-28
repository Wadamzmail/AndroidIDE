package dev.mutwakil.androidide.editor.ui.hover

import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.annotation.StringRes
import dev.mutwakil.androidide.editor.ui.AbstractPopupWindow
import dev.mutwakil.androidide.editor.ui.IDEEditor
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.models.Position
import io.github.rosemoe.sora.event.ClickEvent
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import kotlin.math.max
import kotlin.math.min

/**
 * Shows the quick documentation of a name next to it, or a line on how the search for it goes. Goes away
 * on a touch outside of it, when the caret moves and when the text changes.
 */
class HoverWindow(
	private val ideEditor: IDEEditor,
) : AbstractPopupWindow(ideEditor, FEATURE_SCROLL_AS_CONTENT or FEATURE_HIDE_WHEN_FAST_SCROLL) {
	/** Stays while what it holds changes: a popup takes no other view while it is showing. */
	private val host =
		object : FrameLayout(ideEditor.context) {
			override fun dispatchHoverEvent(event: MotionEvent): Boolean {
				isPointerInside = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
				if (!isPointerInside) onPointerLeave?.invoke()
				return super.dispatchHoverEvent(event)
			}

			override fun dispatchTouchEvent(event: MotionEvent): Boolean {
				// Pressing a button ends the hovering, but not the visit.
				isPointerInside = true
				return super.dispatchTouchEvent(event)
			}
		}

	var isPointerInside = false
		private set

	/** Called when a mouse leaves the window. */
	var onPointerLeave: (() -> Unit)? = null

	/** Called once, when the window goes away for any reason. */
	var onDismiss: (() -> Unit)? = null

	init {
		setContentView(host)
		popup.isOutsideTouchable = true
		popup.setOnDismissListener {
			isPointerInside = false
			val callback = onDismiss
			onDismiss = null
			callback?.invoke()
		}
		ideEditor.subscribeEvent(SelectionChangeEvent::class.java) { _, _ -> dismiss() }
		// A tap on the caret does not move it.
		ideEditor.subscribeEvent(ClickEvent::class.java) { _, _ -> dismiss() }
		ideEditor.subscribeEvent(ContentChangeEvent::class.java) { _, _ -> dismiss() }
	}

	fun show(
		hover: Hover,
		position: Position,
	) = show(position) { it.show(hover) }

	fun showMessage(
		@StringRes message: Int,
		position: Position,
	) = show(position) { it.showMessage(message) }

	private fun show(
		position: Position,
		fill: (HoverContentView) -> Unit,
	) {
		// Made anew each time, so that it always has the colours of the current theme.
		val view = HoverContentView(ideEditor.context, ideEditor.colorScheme, ideEditor.typefaceText)
		fill(view)
		host.removeAllViews()
		host.addView(view)

		val dp = ideEditor.dpUnit
		val margin = (MARGIN_DP * dp).toInt()
		val rowBottom = ideEditor.getCharOffsetY(position.line, position.column).toInt()
		val spaceAbove = rowBottom - ideEditor.rowHeight - margin
		val spaceBelow = ideEditor.height - rowBottom - margin
		val maxWidth = min(ideEditor.width - 2 * margin, (MAX_WIDTH_DP * dp).toInt())
		view.measure(
			MeasureSpec.makeMeasureSpec(max(maxWidth, 0), MeasureSpec.AT_MOST),
			MeasureSpec.makeMeasureSpec((MAX_HEIGHT_DP * dp).toInt(), MeasureSpec.AT_MOST),
		)
		val placement = placeBeside(view.measuredHeight, spaceAbove, spaceBelow)
		val x = ideEditor.getCharOffsetX(position.line, position.column).toInt()
		val y = if (placement.isBelow) rowBottom else spaceAbove + margin - placement.height
		setSize(view.measuredWidth, placement.height)
		setLocationAbsolutely(x.coerceIn(margin, max(margin, ideEditor.width - margin - view.measuredWidth)), y)
		show()
	}

	internal data class Placement(
		val isBelow: Boolean,
		val height: Int,
	)

	internal companion object {
		private const val MARGIN_DP = 8
		private const val MAX_WIDTH_DP = 520
		private const val MAX_HEIGHT_DP = 320

		/** Below the row if [height] fits there, else above it, else where there is more space, cut to it. */
		fun placeBeside(
			height: Int,
			spaceAbove: Int,
			spaceBelow: Int,
		): Placement =
			when {
				height <= spaceBelow -> Placement(isBelow = true, height)
				height <= spaceAbove -> Placement(isBelow = false, height)
				else -> Placement(isBelow = spaceBelow >= spaceAbove, max(spaceAbove, spaceBelow).coerceAtLeast(0))
			}
	}
}
