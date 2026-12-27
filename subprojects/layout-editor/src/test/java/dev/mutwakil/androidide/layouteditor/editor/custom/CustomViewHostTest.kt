package dev.mutwakil.androidide.layouteditor.editor.custom

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.util.AttributeSet
import android.util.Xml
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CustomViewHostTest {
	private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

	private fun show(host: CustomViewHost): CustomViewHost {
		val root = LinearLayout(activity)
		root.addView(host, LinearLayout.LayoutParams(200, 100))
		activity.setContentView(root)
		pass(host)
		return host
	}

	private fun pass(host: CustomViewHost) {
		shadowOf(Looper.getMainLooper()).idle()
		host.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY))
		host.layout(0, 0, 200, 100)
		host.draw(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)))
		shadowOf(Looper.getMainLooper()).idle()
	}

	private open class Fragile(
		context: Context,
		private val failsIn: String,
	) : View(context) {
		private fun failIf(step: String) {
			if (step == failsIn) throw NoClassDefFoundError(step)
		}

		override fun onAttachedToWindow() = failIf("attach")

		override fun onMeasure(
			widthMeasureSpec: Int,
			heightMeasureSpec: Int,
		) {
			failIf("measure")
			super.onMeasure(widthMeasureSpec, heightMeasureSpec)
		}

		override fun onLayout(
			changed: Boolean,
			left: Int,
			top: Int,
			right: Int,
			bottom: Int,
		) = failIf("layout")

		override fun onDraw(canvas: Canvas) = failIf("draw")
	}

	@Test
	fun `a content that throws is replaced by its name`() {
		for (step in listOf("attach", "measure", "layout", "draw")) {
			val host = show(CustomViewHost(activity, "a.Fragile") { Fragile(activity, step) })
			pass(host)
			assertThat(host.content).isNull()
			assertThat(host.childCount).isEqualTo(0)
		}
	}

	@Test
	fun `a content that works is shown at the size of the host`() {
		val host = show(CustomViewHost(activity, "a.Fine") { Fragile(activity, "never") })

		assertThat(host.content!!.parent).isSameInstanceAs(host)
		assertThat(host.content!!.width).isEqualTo(200)
	}

	/** Has a child of its own, as a compound view does. */
	private class Compound(
		context: Context,
		private val limit: Int = 10,
	) : LinearLayout(context) {
		init {
			addView(TextView(context))
		}

		override fun addView(
			child: View,
			index: Int,
			params: ViewGroup.LayoutParams,
		) {
			check(childCount < limit)
			super.addView(child, index, params)
		}
	}

	@Test
	fun `only the layout's children count as children`() {
		val host = show(CustomViewHost(activity, "a.Compound") { Compound(activity) })
		val (first, second, third) = List(3) { TextView(activity) }
		host.addView(first)
		host.addView(third)
		host.addView(second, 1)

		assertThat(host.designChildren).containsExactly(first, second, third).inOrder()
		assertThat(first.parent).isSameInstanceAs(host.content)

		host.removeView(first)
		assertThat(host.designChildren).containsExactly(second, third).inOrder()
		assertThat((host.content as ViewGroup).childCount).isEqualTo(3)
	}

	@Test
	fun `children are kept when the content fails or refuses one`() {
		val host = show(CustomViewHost(activity, "a.Compound") { Compound(activity, limit = 2) })
		val (first, second) = List(2) { TextView(activity) }
		host.addView(first)
		host.addView(second)
		pass(host)

		assertThat(host.content).isNull()
		assertThat(host.designChildren).containsExactly(first, second).inOrder()
	}

	/** Fails while it is laid out, and does not let its children go either. */
	private class Clinging(
		context: Context,
	) : LinearLayout(context) {
		override fun removeView(view: View): Unit = error("mine")

		override fun onLayout(
			changed: Boolean,
			l: Int,
			t: Int,
			r: Int,
			b: Int,
		): Unit = error("layout")
	}

	@Test
	fun `children stay in the layout when the content does not release them`() {
		val host = CustomViewHost(activity, "a.Clinging") { Clinging(activity) }
		val (first, second) = List(2) { TextView(activity) }
		host.addView(first)
		host.addView(second)
		show(host)
		pass(host)

		assertThat(host.content).isNull()
		assertThat(host.designChildren).containsExactly(first, second).inOrder()
	}

	@Test
	fun `a view that is not built is shown with its default`() {
		val host = show(CustomViewHost(activity, "a.Row", createDefault = { LinearLayout(activity) }))
		val child = TextView(activity)
		host.addView(child)

		assertThat(host.isBuilt).isFalse()
		assertThat(child.parent).isInstanceOf(LinearLayout::class.java)
		assertThat(host.designChildren).containsExactly(child)
	}

	@Test
	fun `views are counted by class`() {
		val parser = Xml.newPullParser().apply { setInput(StringReader("""<a.Row><a.Badge /><view class="a.Badge" /></a.Row>""")) }

		assertThat(ProjectViews.countViews(parser)).containsExactly("a.Row", 1, "a.Badge", 2)
	}

	@Test
	fun `a view element has the name of its class`() {
		fun nameOf(xml: String): String {
			val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
			parser.nextTag()
			return with(ProjectViews) { parser.viewClassName }
		}

		assertThat(nameOf("""<view class="a.Badge" />""")).isEqualTo("a.Badge")
		assertThat(nameOf("<a.Badge />")).isEqualTo("a.Badge")
	}

	class OnlyContext(
		context: Context,
	) : View(context)

	class WithAttributes(
		context: Context,
		val attributes: AttributeSet,
	) : View(context, attributes)

	class NotAView

	@Test
	fun `the usual constructors are supported`() {
		assertThat(ProjectViews.instantiate(OnlyContext::class.java, activity, null)).isNotNull()
		assertThat(ProjectViews.instantiate(NotAView::class.java, activity, null)).isNull()

		val view = ProjectViews.instantiate(WithAttributes::class.java, activity, null) as WithAttributes
		assertThat(view.attributes.attributeCount).isEqualTo(0)
	}
}
