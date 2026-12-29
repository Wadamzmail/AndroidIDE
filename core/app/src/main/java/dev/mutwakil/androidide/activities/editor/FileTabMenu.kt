package dev.mutwakil.androidide.activities.editor

import android.view.Menu
import android.view.MenuItem

/**
 * Positions in the menu of a file tab. Its first items are the registered actions, "Close" before all,
 * whose orders are counted from 0. An item without an order goes above them.
 */
internal object FileTabMenu {
	/** For what plugins add. */
	const val ORDER_PLUGIN = 0xFFFE

	/** The last, as this is the largest order that a menu takes. */
	const val ORDER_UNDOCK = 0xFFFF

	fun add(
		menu: Menu,
		order: Int,
		title: CharSequence,
		onClick: () -> Unit,
	): MenuItem =
		menu.add(Menu.NONE, Menu.NONE, order, title).setOnMenuItemClickListener {
			onClick()
			true
		}
}
