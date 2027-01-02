package dev.mutwakil.androidide.git

import android.content.Context
import androidx.annotation.StringRes

/** A text for the user, made where there is no context to read the resources with. */
data class UiText(
	@param:StringRes val id: Int,
	val args: List<Any>,
) {
	constructor(
		@StringRes id: Int,
		vararg args: Any,
	) : this(id, args.toList())

	fun get(context: Context): String = context.getString(id, *args.toTypedArray())
}
