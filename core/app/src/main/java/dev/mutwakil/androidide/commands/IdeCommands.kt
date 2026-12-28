package dev.mutwakil.androidide.commands

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.di.APPLICATION_SCOPE
import dev.mutwakil.androidide.shortcuts.KeymapStore
import org.koin.core.Koin
import org.koin.core.qualifier.named

/** The commands the IDE itself contributes, as opposed to actions wrapped as commands. */
object IdeCommands {
	/**
	 * Registers every built-in command in [registry], titled from [context]'s resources, taking the
	 * services commands depend on from [koin].
	 */
	fun registerAll(
		context: Context,
		registry: CommandRegistry,
		koin: Koin,
	) {
		registry.register(ShowSidebarCommand(context.getString(R.string.command_show_sidebar)))
		registry.register(ShowBottomPanelCommand(context.getString(R.string.command_show_bottom_panel)))
		registry.register(FindFilesCommand(context.getString(R.string.command_find_files)))
		registry.register(DismissCommand(context.getString(R.string.command_dismiss)))
		MainScreenCommand.Destination.entries.forEach { destination ->
			registry.register(MainScreenCommand(context.getString(titleOf(destination)), destination))
		}
		registry.register(
			OpenKeymapFileCommand(
				context.getString(R.string.command_open_keymap_file),
				koin.get<KeymapStore>()::userFile,
				koin.get<CoroutineScope>(named(APPLICATION_SCOPE)),
			),
		)
	}

	private fun titleOf(destination: MainScreenCommand.Destination): Int =
		when (destination) {
			MainScreenCommand.Destination.CREATE_PROJECT -> R.string.create_project
			MainScreenCommand.Destination.OPEN_PROJECT -> R.string.msg_open_existing_project
			MainScreenCommand.Destination.CLONE_REPOSITORY -> R.string.git_clone_repo
			MainScreenCommand.Destination.TERMINAL -> R.string.title_terminal
			MainScreenCommand.Destination.PREFERENCES -> R.string.msg_preferences
		}
}
