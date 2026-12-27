package dev.mutwakil.androidide.layouteditor.tools

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.tabs.TabLayout
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mutwakil.androidide.layouteditor.editor.convert.ConvertImportedXml
import dev.mutwakil.androidide.layouteditor.editor.custom.CustomViewHost
import dev.mutwakil.androidide.layouteditor.editor.custom.designChildren
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** Opening a layout in the editor and saving it must give back the same elements and attributes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LayoutRoundTripTest {
	private val context: Context =
		ContextThemeWrapper(
			RuntimeEnvironment.getApplication(),
			com.google.android.material.R.style.Theme_Material3_DayNight,
		)

	private fun parse(xml: String): XmlLayoutParser {
		val parser = XmlLayoutParser(context)
		val result = parser.processXml(ConvertImportedXml(xml).getXmlConverted(context)!!, context)
		assertWithMessage("$result").that(result).isEqualTo(ValidationResult.Success)
		return parser
	}

	private fun save(
		parser: XmlLayoutParser,
		forEditor: Boolean = false,
	) = XmlLayoutGenerator().generate(parser.root!!, parser.viewAttributeMap, !forEditor)

	/** The elements as lines, with sorted attributes, so that formatting does not matter. */
	private fun outline(xml: String): String {
		val document =
			DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
				org.xml.sax.InputSource(StringReader(xml)),
			)

		fun lines(
			element: Element,
			depth: Int,
		): List<String> {
			val attributes =
				(0 until element.attributes.length).map { element.attributes.item(it).toString() }.sorted()
			val children = (0 until element.childNodes.length).map(element.childNodes::item).filterIsInstance<Element>()
			return listOf("  ".repeat(depth) + element.tagName + " " + attributes) +
				children.flatMap { lines(it, depth + 1) }
		}
		return lines(document.documentElement, 0).joinToString("\n")
	}

	private fun assertUnchanged(xml: String) {
		val parser = parse(xml)
		assertThat(outline(save(parser))).isEqualTo(outline(xml))

		// Undo, redo and the design file go through the editor's own form of the layout.
		val again = XmlLayoutParser(context)
		again.processXml(save(parser, forEditor = true), context)
		assertThat(outline(save(again))).isEqualTo(outline(xml))
	}

	private fun layout(body: String) =
		"""
		<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
			xmlns:app="http://schemas.android.com/apk/res-auto"
			android:layout_width="match_parent"
			android:layout_height="match_parent"
			android:orientation="vertical">
			$body
		</LinearLayout>
		""".trimIndent()

	private val size = """android:layout_width="match_parent" android:layout_height="40dp""""

	@Test
	fun `a view from the project's sources keeps its name and attributes`() {
		assertUnchanged(
			layout(
				"""
				<TextView $size android:text="before" />
				<dev.mutwakil.ui.MyView $size android:id="@+id/mine" app:myColor="#ff0000" />
				<TextView $size android:text="after" />
				""",
			),
		)
	}

	@Test
	fun `views inside a custom layout stay inside it`() {
		assertUnchanged(
			layout(
				"""
				<dev.mutwakil.ui.MyCard $size>
					<TextView $size android:text="a" />
					<dev.mutwakil.ui.MyRow $size><Button $size android:text="b" /></dev.mutwakil.ui.MyRow>
				</dev.mutwakil.ui.MyCard>
				<Button $size android:text="c" />
				""",
			),
		)
	}

	@Test
	fun `a custom view can be the root`() {
		assertUnchanged(
			"""
			<dev.mutwakil.ui.MyScreen xmlns:android="http://schemas.android.com/apk/res/android" $size>
				<TextView $size android:text="a" />
			</dev.mutwakil.ui.MyScreen>
			""".trimIndent(),
		)
	}

	@Test
	fun `a custom view named like a framework one is not replaced by it`() {
		assertUnchanged(layout("""<dev.mutwakil.ui.Button $size /><dev.my_app.ui.Text_View2 $size />"""))
	}

	@Test
	fun `a drawer keeps what is in it`() {
		assertUnchanged(drawer("""android:layout_gravity="start" app:menu="@menu/main"""", "<TextView $size />"))
	}

	@Test
	fun `a navigation view that is not converted is kept`() {
		val xml = drawer("""android:layout_gravity="start"""", "")
		val parser = XmlLayoutParser(context)
		parser.processXml(xml, context)

		assertThat(outline(save(parser))).isEqualTo(outline(xml))
	}

	@Test
	fun `tab items are kept`() {
		val tabs = "com.google.android.material.tabs"
		assertUnchanged(
			layout(
				"""
				<$tabs.TabLayout $size>
					<$tabs.TabItem $size android:text="a" />
					<$tabs.TabItem $size android:text="b" />
				</$tabs.TabLayout>
				<TextView $size android:text="after" />
				""",
			),
		)
	}

	@Test
	fun `tabs show the text of their items`() {
		val tabs = "com.google.android.material.tabs"
		val items = listOf("a", "b").joinToString("") { """<$tabs.TabItem $size android:text="$it" />""" }
		val tabLayout =
			parse(layout("<$tabs.TabLayout $size>$items</$tabs.TabLayout>")).root!!.designChildren.single() as TabLayout

		assertThat(List(tabLayout.tabCount) { tabLayout.getTabAt(it)!!.text }).containsExactly("a", "b").inOrder()
	}

	private fun drawer(
		attributes: String,
		body: String,
	) = """
		<androidx.drawerlayout.widget.DrawerLayout xmlns:android="http://schemas.android.com/apk/res/android"
			xmlns:app="http://schemas.android.com/apk/res-auto"
			android:layout_width="match_parent" android:layout_height="match_parent">
			<LinearLayout $size />
			<com.google.android.material.navigation.NavigationView $size $attributes>
				$body
			</com.google.android.material.navigation.NavigationView>
		</androidx.drawerlayout.widget.DrawerLayout>
		""".trimIndent()

	@Test
	fun `library and framework views without a design class keep their names`() {
		assertUnchanged(
			layout(
				"""
				<com.google.android.material.card.MaterialCardView $size>
					<com.google.android.material.button.MaterialButton $size android:text="a" />
				</com.google.android.material.card.MaterialCardView>
				<androidx.appcompat.widget.AppCompatImageView $size />
				<Space $size />
				<View $size />
				<ViewFlipper $size><TextView $size android:text="b" /></ViewFlipper>
				""",
			),
		)
	}

	@Test
	fun `elements that are not views are kept`() {
		assertUnchanged(
			layout("""<EditText $size><requestFocus /></EditText><TextView $size android:text="after" />"""),
		)
		assertUnchanged(
			"""
			<layout xmlns:android="http://schemas.android.com/apk/res/android">
				<data><variable name="user" type="dev.mutwakil.User" /></data>
				<LinearLayout $size><TextView $size android:text="@{user.name}" /></LinearLayout>
			</layout>
			""".trimIndent(),
		)
	}

	@Test
	fun `an include that cannot be found keeps its layout`() {
		assertUnchanged(layout("""<include layout="@layout/missing" android:id="@+id/bar" />"""))
	}

	@Test
	fun `a custom view that is not built is shown by a host with its name`() {
		val root = parse(layout("""<dev.mutwakil.ui.MyView $size />""")).root!!
		val host = root.designChildren.single() as CustomViewHost

		assertThat(host.className).isEqualTo("dev.mutwakil.ui.MyView")
		assertThat(host.content).isNull()
	}
}
