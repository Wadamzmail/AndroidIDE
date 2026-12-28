package dev.mutwakil.androidide.commands

import com.google.common.truth.Truth.assertThat
import dev.mutwakil.androidide.actions.ActionData
import org.junit.Test

class MainScreenCommandTest {
	private class FakeNavigator(
		override val canNavigate: Boolean,
	) : MainScreenNavigator {
		val opened = mutableListOf<MainScreenCommand.Destination>()

		override fun open(destination: MainScreenCommand.Destination) {
			opened += destination
		}
	}

	private val command = MainScreenCommand("Create project", MainScreenCommand.Destination.CREATE_PROJECT)

	private fun contextOf(vararg capabilities: Any) = CommandContext(ActionData(), capabilities.toList())

	@Test
	fun opensItsDestination() {
		val navigator = FakeNavigator(canNavigate = true)
		val context = contextOf(navigator)

		assertThat(command.isEnabled(context, CommandArguments.EMPTY)).isTrue()
		command.run(context, CommandArguments.EMPTY)

		assertThat(navigator.opened).containsExactly(MainScreenCommand.Destination.CREATE_PROJECT)
	}

	@Test
	fun isDisabledWhileTheMainScreenCannotNavigateAndOnOtherScreens() {
		assertThat(command.isEnabled(contextOf(FakeNavigator(canNavigate = false)), CommandArguments.EMPTY)).isFalse()
		assertThat(command.isEnabled(contextOf(), CommandArguments.EMPTY)).isFalse()
	}
}
