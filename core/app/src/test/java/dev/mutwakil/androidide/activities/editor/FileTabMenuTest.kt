package dev.mutwakil.androidide.activities.editor

import android.app.Activity
import android.app.Application
import android.view.Menu
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.children
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FileTabMenuTest {
	@Test
	fun `closing comes first and undocking last`() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val menu = PopupMenu(activity, View(activity)).menu

		menu.add(Menu.NONE, 1, 22, "Close")
		FileTabMenu.add(menu, FileTabMenu.ORDER_UNDOCK, "Undock") {}
		FileTabMenu.add(menu, FileTabMenu.ORDER_PLUGIN, "Plugin 1") {}
		FileTabMenu.add(menu, FileTabMenu.ORDER_PLUGIN, "Plugin 2") {}
		menu.add(Menu.NONE, 2, 24, "Close all")

		assertThat(menu.children.map { it.title }.toList())
			.containsExactly("Close", "Close all", "Plugin 1", "Plugin 2", "Undock")
			.inOrder()
	}
}
