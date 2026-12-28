package dev.mutwakil.androidide.actions.etc

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.actions.ActionsRegistry
import dev.mutwakil.androidide.commands.CommandRegistry
import dev.mutwakil.androidide.resources.R
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The find actions sit inside the toolbar's Find menu, and Ctrl+F and its siblings must still reach them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FindActionLookupTest {
	private val context =
		ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_AndroidIDE)
	private val menu = FindActionMenu(context, 0)

	@After
	fun tearDown() {
		ActionsRegistry.getInstance().unregisterAction(menu)
	}

	@Test
	fun commandsFindActionsInsideAMenu() {
		ActionsRegistry.getInstance().registerAction(menu)

		listOf(FindInFileAction.ID, FindInProjectAction.ID, ReplaceInProjectAction.ID).forEach { id ->
			assertThat(CommandRegistry.instance.find(id)?.id).isEqualTo(id)
		}
	}
}
