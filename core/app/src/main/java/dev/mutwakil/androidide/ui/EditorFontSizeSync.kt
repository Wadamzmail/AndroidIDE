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
 * text, which flickers, so the size is saved once the pinch rests. Until then it is the only one that
 * waits, in all editors: a pinch in another editor takes its place, and a size saved meanwhile replaces it.
 */
internal class EditorFontSizeSync(
	private val editor: CodeEditor,
	private val sizes: ClosedFloatingPointRange<Float>,
	private val save: (Float) -> Unit,
) {
	private val handler = Handler(Looper.getMainLooper())
	private val saveTask = Runnable { flush() }
	private var isApplying = false

	init {
		editor.subscribeEvent(TextSizeChangeEvent::class.java) { _, _ ->
			if (isApplying) return@subscribeEvent
			waiting = this
			handler.removeCallbacks(saveTask)
			handler.postDelayed(saveTask, SAVE_DELAY_MS)
		}
	}

	/** Saves the size of a pinch now, if one here waits for that. */
	fun flush() {
		handler.removeCallbacks(saveTask)
		if (waiting !== this) return
		waiting = null

		// Even if it is the saved one, as an editor whose pinch this one replaced has another
		val size = pxToSp(editor.textSizePx)
		if (size in sizes) save(size)
	}

	/** Uses the [size] that was just saved. A pinch that still waits is older than that. */
	fun onSaved(size: Float) {
		waiting = null
		apply(size)
	}

	/** Uses the saved [size], in an editor that opens. A pinch that still waits is newer than that. */
	fun apply(size: Float) {
		if (abs(size - pxToSp(editor.textSizePx)) <= 0.01f) return
		isApplying = true
		editor.setTextSize(size)
		isApplying = false
	}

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

		/** The one whose size waits to be saved. Only used on the main thread. */
		private var waiting: EditorFontSizeSync? = null
	}
}
