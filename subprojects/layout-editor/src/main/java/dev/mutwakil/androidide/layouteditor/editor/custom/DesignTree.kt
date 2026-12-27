@file:JvmName("DesignTree")

package dev.mutwakil.androidide.layouteditor.editor.custom

import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import dev.mutwakil.androidide.layouteditor.R

private const val DESIGN_PACKAGE = "dev.mutwakil.androidide.layouteditor.editor.palette."

/** Tags that are views although they start with a small letter. */
private val LOWERCASE_VIEWS = setOf("view", "blink")

/**
 * The tag this view had in the user's layout, or `null` for the editor's own design classes, whose
 * superclass is the tag. It is written back as it was, whatever class shows it in the editor.
 */
var View.sourceTag: String?
	get() = getTag(R.id.layout_editor_source_tag) as? String
	set(value) = setTag(R.id.layout_editor_source_tag, value)

/** The class name the user knows this view by. */
val View.designClassName: String
	get() = sourceTag ?: javaClass.superclass.name

/** The children that come from the layout, without those a custom view made for itself. */
val View.designChildren: List<View>
	get() =
		when (this) {
			is CustomViewHost -> layoutChildren
			is ViewGroup -> children.toList()
			else -> emptyList()
		}

/** The view that has this one in its [designChildren]. */
val View.designParent: ViewGroup?
	get() {
		val parent = parent as? ViewGroup
		return parent?.getTag(R.id.layout_editor_custom_view_host) as? CustomViewHost ?: parent
	}

/** The view that places the children: the content of a custom view, if it is shown. */
val ViewGroup.designContainer: ViewGroup
	get() = (this as? CustomViewHost)?.content as? ViewGroup ?: this

fun isDesignClass(tag: String): Boolean = tag.startsWith(DESIGN_PACKAGE)

/** `false` for elements such as `requestFocus` or data binding's `data`, which nothing displays. */
fun isViewTag(tag: String): Boolean = '.' in tag || tag.first().isUpperCase() || tag in LOWERCASE_VIEWS
