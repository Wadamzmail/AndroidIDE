package dev.mutwakil.androidide.layouteditor.editor.palette.layouts

import android.content.Context
import android.graphics.Canvas
import androidx.drawerlayout.widget.DrawerLayout
import dev.mutwakil.androidide.layouteditor.utils.Constants
import dev.mutwakil.androidide.layouteditor.utils.Utils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

class DrawerLayoutDesign(
	context: Context,
) : DrawerLayout(context) {
	private var drawStrokeEnabled = false
	private var isBlueprint = false

	private val logger: Logger = LoggerFactory.getLogger(DrawerLayoutDesign::class.java)

	/** Fills the space it gets, because a [DrawerLayout] throws when its size is not exact. */
	override fun onMeasure(
		widthMeasureSpec: Int,
		heightMeasureSpec: Int,
	) = super.onMeasure(exactly(widthMeasureSpec), exactly(heightMeasureSpec))

	private fun exactly(spec: Int) = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(spec), MeasureSpec.EXACTLY)

	override fun dispatchDraw(canvas: Canvas) {
		super.dispatchDraw(canvas)

		if (drawStrokeEnabled) {
			Utils.drawDashPathStroke(
				this,
				canvas,
				if (isBlueprint) Constants.BLUEPRINT_DASH_COLOR else Constants.DESIGN_DASH_COLOR,
			)
		}
	}

	override fun draw(canvas: Canvas) {
		if (isBlueprint) {
			Utils.drawDashPathStroke(this, canvas, Constants.BLUEPRINT_DASH_COLOR)
		} else {
			super.draw(canvas)
		}
	}

	fun setStrokeEnabled(enabled: Boolean) {
		drawStrokeEnabled = enabled
		invalidate()
	}

	fun setBlueprint(isBlueprint: Boolean) {
		this.isBlueprint = isBlueprint
		invalidate()
	}

	override fun onAttachedToWindow() {
		try {
			super.onAttachedToWindow()
		} catch (e: Exception) {
			logger.error("Error in previewing DrawerLayoutDesign", e)
		}
	}
}
