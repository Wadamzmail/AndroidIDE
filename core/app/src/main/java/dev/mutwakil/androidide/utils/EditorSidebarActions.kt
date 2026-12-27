/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.utils

import org.slf4j.LoggerFactory
import org.greenrobot.eventbus.EventBus
import dev.mutwakil.androidide.plugins.manager.core.PluginManager
import dev.mutwakil.androidide.plugins.extensions.UIExtension
import dev.mutwakil.androidide.plugins.IPlugin
import dev.mutwakil.androidide.eventbus.events.plugin.PluginCrashedEvent
import dev.mutwakil.androidide.actions.SidebarSlotManager
import dev.mutwakil.androidide.actions.PluginSidebarActionItem
import android.util.Log
import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.annotation.IdRes
import androidx.core.view.forEach
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.createGraph
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.fragment.FragmentNavigatorDestinationBuilder
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.get
import androidx.navigation.navOptions
import com.google.android.material.navigation.NavigationBarMenuView
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.ActionItem
import dev.mutwakil.androidide.actions.ActionsRegistry
import dev.mutwakil.androidide.actions.FillMenuParams
import dev.mutwakil.androidide.actions.SidebarActionItem
import dev.mutwakil.androidide.actions.internal.DefaultActionsRegistry
import dev.mutwakil.androidide.actions.sidebar.AssetStudioSidebarAction
import dev.mutwakil.androidide.actions.sidebar.BuildVariantsSidebarAction
import dev.mutwakil.androidide.actions.sidebar.CloseProjectSidebarAction
import dev.mutwakil.androidide.actions.sidebar.FileTreeSidebarAction
import dev.mutwakil.androidide.actions.sidebar.OutlineSidebarAction
import dev.mutwakil.androidide.actions.sidebar.PreferencesSidebarAction
import dev.mutwakil.androidide.actions.sidebar.SubModuleSidebarAction
import dev.mutwakil.androidide.actions.sidebar.TerminalSidebarAction
import dev.mutwakil.androidide.databinding.FragmentEditorSidebarBinding
import dev.mutwakil.androidide.fragments.sidebar.EditorSidebarFragment
import dev.mutwakil.androidide.fragments.sidebar.FileTreeFragment
import java.lang.ref.WeakReference


/**
 * Sets up the actions that are shown in the
 * [EditorActivityKt][dev.mutwakil.androidide.activities.editor.EditorActivityKt]'s drawer's sidebar.
 *
 * @author Akash Yadav
 */
internal object EditorSidebarActions {

    @JvmStatic
    fun registerActions(context: Context) {
        val registry = ActionsRegistry.getInstance()
        var order = -1
        // Drops the items of plugins that were disabled since the last registration.
        registry.clearActions(ActionItem.Location.EDITOR_SIDEBAR)

        @Suppress("KotlinConstantConditions")
        registry.registerAction(FileTreeSidebarAction(context, ++order))
        registry.registerAction(OutlineSidebarAction(context, ++order))
        registry.registerAction(BuildVariantsSidebarAction(context, ++order))
        registry.registerAction(AssetStudioSidebarAction(context, ++order))
        registry.registerAction(SubModuleSidebarAction(context, ++order))
        registry.registerAction(TerminalSidebarAction(context, ++order))
        registry.registerAction(PreferencesSidebarAction(context, ++order))
        registry.registerAction(CloseProjectSidebarAction(context, ++order))
        registerPluginSidebarActions(context, registry, ++order)
    }

    private fun registerPluginSidebarActions(context: Context, registry: ActionsRegistry, startOrder: Int) {
        var order = startOrder
        val pluginManager = PluginManager.getInstance() ?: return

        pluginManager.getAllPluginInstances()
            .filterIsInstance<UIExtension>()
            .forEach { plugin ->
                val pluginId = pluginManager.getPluginIdForInstance(plugin as IPlugin) ?: return@forEach
                try {
                    val declaredSlots = SidebarSlotManager.getDeclaredSlots(pluginId)
                    val items = plugin.getSideMenuItems()
                    if (items.size > declaredSlots) {
                        log.warn(
                            "Plugin '{}' returned {} sidebar items but declared {}, skipping",
                            pluginId, items.size, declaredSlots
                        )
                        return@forEach
                    }
                    items.forEach {
                        registry.registerAction(PluginSidebarActionItem(context, it, order++, pluginId))
                    }
                } catch (e: Exception) {
                    log.error("Plugin '{}' crashed in getSideMenuItems()", pluginId, e)
                    val result = pluginManager.recordPluginCrash(pluginId)
                    val wasDisabled = result is PluginManager.CrashResult.Disabled
                    val crashCount = when (result) {
                        is PluginManager.CrashResult.Recorded -> result.crashCount
                        is PluginManager.CrashResult.Disabled -> pluginManager.crashTracker.getCrashCount(pluginId)
                    }
                    EventBus.getDefault().post(
                        PluginCrashedEvent(pluginId, result.pluginName, crashCount, wasDisabled, Log.getStackTraceString(e))
                    )
                }
            }
    }

    private val log = LoggerFactory.getLogger("EditorSidebarActions")

    @JvmStatic
    fun setup(sidebarFragment: EditorSidebarFragment) {
        val binding = sidebarFragment.getBinding() ?: return
        val controller = binding.editorSidebarFragmentContainer.getFragment<NavHostFragment>().navController
        val context = sidebarFragment.requireContext()
        val rail = binding.navigation

        val registry = ActionsRegistry.getInstance()
        val actions = registry.getActions(ActionItem.Location.EDITOR_SIDEBAR)
        if (actions.isEmpty()) {
            return
        }

        rail.background = (rail.background as MaterialShapeDrawable).apply {
            shapeAppearanceModel = shapeAppearanceModel.roundedOnRight()
        }

        rail.menu.clear()

        val data = ActionData()
        data.put(Context::class.java, context) // needed for inflating the menu

        val titleRef = WeakReference(binding.title)
        val fileTreeSearchRef = WeakReference(binding.fileTreeSearch)
        binding.fileTreeSearch?.setOnClickListener {
            val navHostFragment = binding.editorSidebarFragmentContainer.getFragment<NavHostFragment>()
            val fileTreeFragment =
                navHostFragment.childFragmentManager.primaryNavigationFragment as? FileTreeFragment
            fileTreeFragment?.toggleSearch()
        }
        val params = FillMenuParams(
            data, ActionItem.Location.EDITOR_SIDEBAR,
            rail.menu
        ) { actionsRegistry, action, item, actionsData ->

            action as SidebarActionItem

            if (action.fragmentClass == null) {
                // this action does not show any fragment
                // execute the action instead
                (actionsRegistry as DefaultActionsRegistry).executeAction(action, actionsData)
                return@FillMenuParams true
            }

            return@FillMenuParams try {
                controller.navigate(action.id, navOptions {
                    launchSingleTop = true
                    restoreState = true
                })

                // Return true only if the destination we've navigated to matches the MenuItem
                val result = controller.currentDestination?.matchDestination(action.id) == true
                if (result) {
                    item.isChecked = true
                    titleRef.get()?.text = item.title
                }

                result
            } catch (e: IllegalArgumentException) {
                false
            }
        }

        registry.fillMenu(params)

        controller.graph = controller.createGraph(startDestination = FileTreeSidebarAction.ID) {
            actions.forEach { (actionId, action) ->
                if (action !is SidebarActionItem) {
                    throw IllegalStateException(
                        "Actions registered at location ${ActionItem.Location.EDITOR_SIDEBAR}" +
                                " must implement ${SidebarActionItem::class.java.simpleName}"
                    )
                }

                val fragment = action.fragmentClass ?: return@forEach

                val builder = FragmentNavigatorDestinationBuilder(
                    provider[FragmentNavigator::class],
                    actionId,
                    fragment
                )

                builder.apply {
                    action.apply { buildNavigation() }
                }

                destination(builder)
            }
        }

        val railRef = WeakReference(rail)
        controller.addOnDestinationChangedListener(
            object : NavController.OnDestinationChangedListener {
                override fun onDestinationChanged(
                    controller: NavController,
                    destination: NavDestination,
                    arguments: Bundle?
                ) {
                    val railView = railRef.get()
                    if (railView == null) {
                        controller.removeOnDestinationChangedListener(this)
                        return
                    }
                    railView.menu.forEach { item ->
                        if (destination.matchDestination(item.itemId)) {
                            item.isChecked = true
                            titleRef.get()?.text = item.title
                        }
                    }
                    fileTreeSearchRef.get()?.isVisible =
                        destination.matchDestination(FileTreeSidebarAction.ID)
                }
            })
        // make sure the 'File tree' item is checked by default
        rail.menu.findItem(FileTreeSidebarAction.ID.hashCode())?.also {
            it.isChecked = true
            binding.title.text = it.title
        }

        rail.viewTreeObserver.addOnPreDrawListener {
            val railView = railRef.get()
            if (railView != null) {

                // set long click action to terminal action
                // noinspection RestrictedApi
                (railView.menuView as NavigationBarMenuView)
                    .findViewById<View>(TerminalSidebarAction.ID.hashCode())
                    ?.setOnLongClickListener {
                        TerminalSidebarAction.startTerminalActivity(data, true)
                        true
                    }
            }
            true
        }
    }

    /**
     * Determines whether the given `route` matches the NavDestination. This handles
     * both the default case (the destination's route matches the given route) and the nested case where
     * the given route is a parent/grandparent/etc of the destination.
     */
    @JvmStatic
    internal fun NavDestination.matchDestination(route: String): Boolean =
        hierarchy.any { it.route == route }

    @JvmStatic
    internal fun NavDestination.matchDestination(@IdRes destId: Int): Boolean =
        hierarchy.any { it.id == destId }

    @JvmStatic
    internal fun ShapeAppearanceModel.roundedOnRight(cornerSize: Float = 28f): ShapeAppearanceModel {
        return toBuilder().run {
            setTopRightCorner(CornerFamily.ROUNDED, cornerSize)
            setBottomRightCorner(CornerFamily.ROUNDED, cornerSize)
            build()
        }
    }

    @JvmStatic
    fun removeFragmentFromCache(fragmentId: String) {
        //TODO
    }
}

inline fun <reified T : Fragment> FragmentEditorSidebarBinding.getSidebarFragment(): T? {
    val navHostFragment = editorSidebarFragmentContainer.getFragment<NavHostFragment>()
    return navHostFragment.childFragmentManager.primaryNavigationFragment as? T
}