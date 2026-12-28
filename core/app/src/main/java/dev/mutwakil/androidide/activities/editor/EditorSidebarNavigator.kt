package dev.mutwakil.androidide.activities.editor

import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.ActionsRegistry
import dev.mutwakil.androidide.actions.SidebarActionItem
import dev.mutwakil.androidide.commands.SidebarNavigator
import dev.mutwakil.androidide.viewmodel.EditorViewModel

/**
 * [SidebarNavigator] for the editor's start drawer.
 *
 * @param viewModel Holds the drawer state and the sidebar's destination.
 * @param isDrawerOpen Reads the drawer itself, because opening it by swipe or the hamburger does
 * not update [EditorViewModel.startDrawerOpened].
 */
internal class EditorSidebarNavigator(
	private val viewModel: EditorViewModel,
	private val isDrawerOpen: () -> Boolean,
) : SidebarNavigator {
	// Rail items without a fragment run an action instead of showing a destination.
	override fun hasDestination(destination: String): Boolean =
		(ActionsRegistry.getInstance().findAction(ActionItem.Location.EDITOR_SIDEBAR, destination) as? SidebarActionItem)
			?.fragmentClass != null

	override fun isOpenOn(destination: String): Boolean = isDrawerOpen() && viewModel.sidebarDestination == destination

	override fun open(destination: String) {
		viewModel.startDrawerOpened = true
		viewModel.requestSidebarDestination(destination)
	}

	override fun close() {
		viewModel.startDrawerOpened = false
	}
}
