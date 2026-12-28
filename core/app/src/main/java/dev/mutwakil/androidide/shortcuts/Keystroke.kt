package dev.mutwakil.androidide.shortcuts

import android.view.KeyEvent

/** The modifier keys held during a key press. */
data class KeyModifiers(
	val ctrl: Boolean,
	val shift: Boolean,
	val alt: Boolean,
	val meta: Boolean,
) {
	companion object {
		/** No modifier held. */
		val NONE = KeyModifiers(ctrl = false, shift = false, alt = false, meta = false)

		/**
		 * Decodes a [KeyEvent] meta state.
		 *
		 * Uses bit masks rather than `KeyEvent` methods so it also runs in plain JVM tests,
		 * where the android.jar methods are stubs.
		 */
		fun fromMetaState(metaState: Int) =
			KeyModifiers(
				ctrl = metaState and KeyEvent.META_CTRL_ON != 0,
				shift = metaState and KeyEvent.META_SHIFT_ON != 0,
				// Android sets META_ALT_ON for AltGr too, which types characters on many layouts.
				alt = metaState and KeyEvent.META_ALT_LEFT_ON != 0,
				meta = metaState and KeyEvent.META_META_ON != 0,
			)
	}
}

/** A single key press: a key code together with the modifiers held. */
data class Keystroke(
	val keyCode: Int,
	val modifiers: KeyModifiers,
) {
	companion object {
		/** Builds the keystroke that [event] represents. */
		fun from(event: KeyEvent) = Keystroke(event.keyCode, KeyModifiers.fromMetaState(event.metaState))
	}
}

/** An ordered, non-empty series of [Keystroke]s that triggers a binding. */
data class KeySequence(
	val strokes: List<Keystroke>,
) {
	init {
		require(strokes.isNotEmpty()) { "A key sequence needs at least one keystroke" }
	}
}

/**
 * Whether this key writes or deletes text in the code editor. Shortcuts with Ctrl, Alt or Meta, and
 * keys such as Escape, do not, so they work while code is being typed.
 */
internal fun KeyEvent.typesText(): Boolean {
	val modifiers = KeyModifiers.fromMetaState(metaState)
	if (modifiers.ctrl || modifiers.alt || modifiers.meta) return false
	return unicodeChar != 0 || keyCode in TEXT_EDITING_KEYS
}

private val TEXT_EDITING_KEYS =
	setOf(
		KeyEvent.KEYCODE_ENTER,
		KeyEvent.KEYCODE_NUMPAD_ENTER,
		KeyEvent.KEYCODE_TAB,
		KeyEvent.KEYCODE_SPACE,
		KeyEvent.KEYCODE_DEL,
		KeyEvent.KEYCODE_FORWARD_DEL,
	)
