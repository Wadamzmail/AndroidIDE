package dev.mutwakil.androidide.commands

/** Opens the screens that the main screen's buttons open. */
interface MainScreenNavigator {
	/** Whether the main screen can leave what it shows now. */
	val canNavigate: Boolean

	/** Opens the screen behind [destination]. */
	fun open(destination: MainScreenCommand.Destination)
}

/**
 * Does what one of the main screen's buttons does. The buttons are not actions here, so a key
 * binding needs a command to refer to.
 *
 * @property title Human-readable name.
 * @property destination What the command opens.
 */
class MainScreenCommand(
	override val title: String,
	private val destination: Destination,
) : Command {
	override val id: String
		get() = destination.commandId

	override fun isEnabled(
		context: CommandContext,
		arguments: CommandArguments,
	): Boolean = context.capability<MainScreenNavigator>()?.canNavigate == true

	override fun run(
		context: CommandContext,
		arguments: CommandArguments,
	) {
		context.capability<MainScreenNavigator>()?.open(destination)
	}

	/** What a [MainScreenCommand] opens, with the ID that key bindings refer to. */
	enum class Destination(
		val commandId: String,
	) {
		CREATE_PROJECT("ide.main.createProject"),
		OPEN_PROJECT("ide.main.openProject"),
		CLONE_REPOSITORY("ide.main.cloneRepository"),
		TERMINAL("ide.main.openTerminal"),
		PREFERENCES("ide.main.preferences"),
	}
}
