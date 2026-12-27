package dev.mutwakil.androidide.layouteditor.editor.callers.parentcallers

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.GravityCompat
import androidx.core.view.children
import androidx.drawerlayout.widget.DrawerLayout
import dev.mutwakil.androidide.layouteditor.utils.Constants

object DrawerLayoutCaller {
	/**
	 * Makes [target] a drawer, which is closed at first. A gravity that [DrawerLayout] would throw
	 * for, such as `top` or an edge that has a drawer already, leaves [target] shown as content.
	 */
	@JvmStatic
	@SuppressLint("RtlHardcoded")
	fun setLayoutGravity(
		target: View,
		value: String,
		context: Context,
	) {
		val params = target.layoutParams as? DrawerLayout.LayoutParams ?: return
		val gravity = value.split('|').fold(Gravity.NO_GRAVITY) { all, flag -> all or (Constants.gravityMap[flag.trim()] ?: 0) }
		val edge = edgeOf(gravity, target)
		val isTaken =
			(target.parent as? ViewGroup)?.children.orEmpty().any {
				it !== target && edgeOf((it.layoutParams as DrawerLayout.LayoutParams).gravity, target) == edge
			}
		params.gravity = if ((edge == Gravity.LEFT || edge == Gravity.RIGHT) && !isTaken) gravity else Gravity.NO_GRAVITY
		target.requestLayout()
	}

	private fun edgeOf(
		gravity: Int,
		view: View,
	): Int = GravityCompat.getAbsoluteGravity(gravity, view.layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
}
