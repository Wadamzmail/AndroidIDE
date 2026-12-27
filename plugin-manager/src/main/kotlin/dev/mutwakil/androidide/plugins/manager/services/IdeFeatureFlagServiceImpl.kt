package dev.mutwakil.androidide.plugins.manager.services

import dev.mutwakil.androidide.plugins.services.IdeFeatureFlagService

/** AndroidIDE has no experiments switch, so experiments are always reported as off. */
class IdeFeatureFlagServiceImpl : IdeFeatureFlagService {
	override fun isExperimentsEnabled(): Boolean = false
}
