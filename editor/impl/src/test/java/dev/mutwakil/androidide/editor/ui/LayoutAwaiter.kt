package dev.mutwakil.androidide.editor.ui

import android.os.Looper
import org.robolectric.Shadows.shadowOf

/**
 * Waits until the lines are measured. That happens on another thread after the text is set, and an edit
 * before it is done fails inside sora-editor.
 */
internal fun IDEEditor.awaitLayout() {
	val end = System.currentTimeMillis() + 10_000
	do {
		shadowOf(Looper.getMainLooper()).idle()
		// Not editable while it measures.
		if (isEditable) return
		Thread.sleep(5)
	} while (System.currentTimeMillis() < end)
	error("The lines were not measured in time")
}
