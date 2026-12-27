package dev.mutwakil.androidide.eventbus.events.plugin

import dev.mutwakil.androidide.eventbus.events.Event

class PluginCrashedEvent(
	val pluginId: String,
	val pluginName: String,
	val crashCount: Int,
	val wasDisabled: Boolean,
	val stackTrace: String,
) : Event()
