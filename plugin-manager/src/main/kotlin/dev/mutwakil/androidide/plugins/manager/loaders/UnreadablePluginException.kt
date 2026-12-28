package dev.mutwakil.androidide.plugins.manager.loaders

/** Why Android could not read a plugin file. It only answers with null, so [PluginLoader] looks itself. */
sealed class UnreadablePluginException(
	message: String,
) : IllegalArgumentException(message) {
	/** Not a whole archive: a download that stopped, or another kind of file. */
	class Incomplete(
		fileName: String,
	) : UnreadablePluginException("$fileName is not a complete plugin archive")

	/** Android reads nothing from a package made for a newer version than its own. */
	class NeedsNewerAndroid(
		val requiredApi: Int,
	) : UnreadablePluginException("The plugin needs Android API $requiredApi")

	/** A readable package without a plugin's metadata. */
	class NotAPlugin(
		fileName: String,
	) : UnreadablePluginException("Plugin manifest not found in: $fileName")
}
