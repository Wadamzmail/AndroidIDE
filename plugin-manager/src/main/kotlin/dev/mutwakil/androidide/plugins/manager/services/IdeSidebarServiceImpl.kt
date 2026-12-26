

package dev.mutwakil.androidide.plugins.manager.services

import dev.mutwakil.androidide.actions.SidebarSlotManager
import dev.mutwakil.androidide.plugins.services.IdeSidebarService

class IdeSidebarServiceImpl(
	private val pluginId: String,
) : IdeSidebarService {
	override fun getAvailableSidebarSlots(): Int = Int.MAX_VALUE

	override fun canAddSidebarItems(count: Int): Boolean = true

	override fun getMaxSidebarItems(): Int = Int.MAX_VALUE

	override fun getCurrentSidebarItemCount(): Int = SidebarSlotManager.getTotalItemCount()

	override fun getDeclaredSidebarSlots(): Int = SidebarSlotManager.getDeclaredSlots(pluginId)
}
