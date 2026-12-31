package dev.mutwakil.androidide.ui

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.util.TypedValue.COMPLEX_UNIT_SP
import io.github.rosemoe.sora.event.TextSizeChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import kotlin.math.abs

/**
 * Keeps the font size preference and the text size of [editor] the same, both in sp.
 *
 * A pinch changes the text size many times a second. Each save makes every open editor lay out its whole
 * text, which flickers, so the size is saved once the pinch rests.
 */
internal class EditorFontSizeSync(
	private val editor: CodeEditor,
	private val sizes: ClosedFloatingPointRange<Float>,
	private val saved: () -> Float,
	private val save: (Float) -> Unit,
) {
	private val handler = Handler(Looper.getMainLooper())
	private var isPending = false
	private var isApplying = false

	/** Which of the changes in all editors was the last one here. */
	private var change = 0
	private val saveTask = Runnable { flush() }

	init {
		editor.subscribeEvent(TextSizeChangeEvent::class.java) { _, _ ->
			if (isApplying) return@subscribeEvent
			isPending = true
			change = ++lastChange
			handler.removeCallbacks(saveTask)
			handler.postDelayed(saveTask, SAVE_DELAY_MS)
		}
	}

	/** Saves a changed text size now, unless another editor has a newer one, saved or not. */
	fun flush() {
		handler.removeCallbacks(saveTask)
		if (!isPending) return
		isPending = false
		if (change != lastChange) return

		val size = pxToSp(editor.textSizePx)
		if (size in sizes && !isSame(size, saved())) save(size)
	}

	/**
	 * Uses the saved [size], unless the editor has it already, as the one that the pinch was in does. If
	 * the last change of all was here and is yet to be saved, it is newer, and stays.
	 */
	fun apply(size: Float) {
		if (isPending && change == lastChange) return
		isPending = false
		handler.removeCallbacks(saveTask)
		if (isSame(size, pxToSp(editor.textSizePx))) return
		isApplying = true
		editor.setTextSize(size)
		isApplying = false
	}

	private fun isSame(
		a: Float,
		b: Float,
	) = abs(a - b) <= 0.01f

	private fun pxToSp(px: Float): Float {
		val metrics = editor.resources.displayMetrics
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
			TypedValue.deriveDimension(COMPLEX_UNIT_SP, px, metrics)
		} else {
			@Suppress("DEPRECATION")
			px / metrics.scaledDensity
		}
	}

	companion object {
		const val SAVE_DELAY_MS = 300L

		/** Counts the changes in all editors. Only used on the main thread. */
		private var lastChange = 0
	}
}
