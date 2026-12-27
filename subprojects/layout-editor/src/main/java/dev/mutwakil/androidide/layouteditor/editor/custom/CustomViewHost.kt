package dev.mutwakil.androidide.layouteditor.editor.custom

import android.animation.LayoutTransition
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Parcelable
import android.util.Log
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.mutwakil.androidide.layouteditor.R
import dev.mutwakil.androidide.layouteditor.utils.Constants
import dev.mutwakil.androidide.layouteditor.utils.Utils

/**
 * Stands in the editor for a view that is not on the IDE's classpath, such as one from the user's
 * sources. It shows [content]: the real view from the project's last build, or else a default for it
 * that the IDE has. Without either it shows the class name.
 *
 * The real view is the user's code running in the IDE, so what it throws while it is attached,
 * measured, laid out or drawn is caught here, and the name is shown from then on.
 */
class CustomViewHost(
	context: Context,
	val className: String,
	private val createDefault: () -> View? = { null },
	private val createContent: () -> View? = { null },
) : FrameLayout(context) {
	var content: View? = createContent()
		private set

	/** Whether the project's last build has this view. */
	val isBuilt = content != null

	init {
		if (content == null) content = createDefault()
	}

	/** What the user's layout puts in this view. The content's own children are not in it. */
	private val added = mutableListOf<View>()

	/** Children that a dropped content would not let go of. They are not shown, but stay in the layout. */
	private val stranded = mutableListOf<View>()

	private val container: ViewGroup?
		get() = content as? ViewGroup

	private var strokeEnabled = false
	private var blueprint = false
	private val labelPadding = Utils.pxToDp(context, 8)
	private val label =
		Paint(Paint.ANTI_ALIAS_FLAG).apply {
			textSize = 12 * resources.displayMetrics.scaledDensity
			textAlign = Paint.Align.CENTER
		}

	private val simpleName: String
		get() = className.substringAfterLast('.')

	val layoutChildren: List<View>
		get() {
			val parent = container ?: this
			added.retainAll { it.parent === parent || it in stranded }
			return if (stranded.isEmpty()) added.sortedBy { parent.indexOfChild(it) } else added.toList()
		}

	init {
		// Its parent does not tell, because it is added only once this view is attached.
		content?.setTag(R.id.layout_editor_custom_view_host, this)
		descendantFocusability = FOCUS_BLOCK_DESCENDANTS
		addOnAttachStateChangeListener(
			object : OnAttachStateChangeListener {
				// Posted, because only a view added to an attached parent is attached within the call.
				override fun onViewAttachedToWindow(v: View) {
					post(::attachContent)
				}

				override fun onViewDetachedFromWindow(v: View) = Unit
			},
		)
	}

	fun recreate(): CustomViewHost = CustomViewHost(context, className, createDefault, createContent)

	private fun attachContent() {
		val view = content ?: return
		if (view.parent == null && isAttachedToWindow) {
			guarded { super.addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
		}
	}

	/** The view that [attribute] applies to: this one for its place in its parent, else the content. */
	fun targetOf(attribute: String): View {
		val name = attribute.substringAfter(':')
		val isPlacement = name.startsWith("layout_") || name.startsWith("translation") || name in setOf("id", "visibility")
		return if (isPlacement) this else content ?: this
	}

	override fun addView(
		child: View,
		index: Int,
	) {
		if (container == null) {
			super.addView(child, index)
		} else {
			addToContent(child, index) { parent, at -> parent.addView(child, at) }
		}
	}

	override fun addView(
		child: View,
		index: Int,
		params: ViewGroup.LayoutParams,
	) {
		if (container == null) {
			super.addView(child, index, params)
			added += child
		} else {
			addToContent(child, index) { parent, at -> parent.addView(child, at, params) }
		}
	}

	private fun addToContent(
		child: View,
		index: Int,
		add: (ViewGroup, Int) -> Unit,
	) {
		val parent = container ?: return
		// Count from the layout's children: the content may have put some of its own before them.
		val at = layoutChildren.getOrNull(index)?.let(parent::indexOfChild) ?: -1
		val isAdded = guarded { add(parent, at) }
		if (isAdded && child.parent === parent) {
			added += child
		} else {
			(child.parent as? ViewGroup)?.removeView(child)
			dropContent()
			super.addView(child, index)
		}
	}

	override fun removeView(view: View) {
		val parent = container
		if (parent != null && view.parent === parent) parent.removeView(view) else super.removeView(view)
		added -= view
		stranded -= view
	}

	/** Runs the user's code. Returns `false`, and stops showing the content, if it threw. */
	private inline fun guarded(block: () -> Unit): Boolean =
		try {
			block()
			true
		} catch (e: Throwable) {
			Log.w(TAG, "$className failed in the layout editor", e)
			isBroken = true
			post(::dropContent)
			false
		}

	/** Set until [dropContent] runs, because a view cannot be removed while its parent draws. */
	private var isBroken = false

	private fun dropContent() {
		val view = content ?: return
		val kept = layoutChildren
		container?.let { parent -> kept.forEach { runCatching { parent.removeView(it) } } }
		content = null
		added.clear()
		runCatching { super.removeView(view) }
		isBroken = false
		for (child in kept) {
			if (child.parent == null) {
				super.addView(child, -1)
			} else {
				stranded += child
				added += child
			}
		}
		requestLayout()
		invalidate()
	}

	override fun onMeasure(
		widthMeasureSpec: Int,
		heightMeasureSpec: Int,
	) {
		val view = content?.takeIf { !isBroken && it.parent === this }
		if (view != null && guarded { view.measure(widthMeasureSpec, heightMeasureSpec) }) {
			setMeasuredDimension(
				resolveSize(maxOf(view.measuredWidth, suggestedMinimumWidth), widthMeasureSpec),
				resolveSize(maxOf(view.measuredHeight, suggestedMinimumHeight), heightMeasureSpec),
			)
			return
		}
		if (content == null) super.onMeasure(widthMeasureSpec, heightMeasureSpec) else setMeasuredDimension(0, 0)
		if (content == null && childCount > 0) return

		val width = (label.measureText(simpleName) + 2 * labelPadding).toInt()
		val height = (label.fontSpacing + 2 * labelPadding).toInt()
		setMeasuredDimension(
			resolveSize(maxOf(measuredWidth, width), widthMeasureSpec),
			resolveSize(maxOf(measuredHeight, height), heightMeasureSpec),
		)
	}

	override fun onLayout(
		changed: Boolean,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
	) {
		val view = content
		when {
			view == null -> super.onLayout(changed, left, top, right, bottom)
			!isBroken && view.parent === this -> guarded { view.layout(0, 0, right - left, bottom - top) }
		}
	}

	override fun dispatchDraw(canvas: Canvas) {
		val save = canvas.save()
		val isDrawn = !isBroken && content?.parent === this && guarded { super.dispatchDraw(canvas) }
		canvas.restoreToCount(save)

		if (!isDrawn && content == null) super.dispatchDraw(canvas)
		if (!isDrawn && layoutChildren.isEmpty()) drawName(canvas)
		if (strokeEnabled || blueprint || !isDrawn) Utils.drawDashPathStroke(this, canvas, strokeColor)
	}

	private val strokeColor: Int
		get() = if (blueprint) Constants.BLUEPRINT_DASH_COLOR else Constants.DESIGN_DASH_COLOR

	private fun drawName(canvas: Canvas) {
		label.color = strokeColor
		canvas.drawText(simpleName, width / 2f, (height - label.ascent() - label.descent()) / 2f, label)
	}

	/**
	 * Draws the content again through [dispatchDraw]. Otherwise the framework would draw a content that
	 * invalidated only itself without going through this view, and nothing would catch what it throws.
	 */
	override fun onDescendantInvalidated(
		child: View,
		target: View,
	) {
		super.onDescendantInvalidated(child, target)
		invalidate()
	}

	/** Touches select this view, unless they are on a child that can be selected itself. */
	override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
		layoutChildren.none { child ->
			val bounds = Rect(0, 0, child.width, child.height)
			offsetDescendantRectToMyCoords(child, bounds)
			bounds.contains(event.x.toInt(), event.y.toInt())
		}

	// The saved state can hold the user's classes, which the IDE cannot read back.
	override fun dispatchSaveInstanceState(container: SparseArray<Parcelable>) = Unit

	override fun dispatchRestoreInstanceState(container: SparseArray<Parcelable>) = Unit

	/** Ignored, so that the content appears at once and is not animated by the editor. */
	override fun setLayoutTransition(transition: LayoutTransition?) = Unit

	/** Called by name from the design editor, as on its other views. */
	fun setStrokeEnabled(enabled: Boolean) {
		strokeEnabled = enabled
		invalidate()
	}

	/** Called by name from the design editor, as on its other views. */
	fun setBlueprint(isBlueprint: Boolean) {
		blueprint = isBlueprint
		invalidate()
	}

	private companion object {
		const val TAG = "CustomViewHost"
	}
}
