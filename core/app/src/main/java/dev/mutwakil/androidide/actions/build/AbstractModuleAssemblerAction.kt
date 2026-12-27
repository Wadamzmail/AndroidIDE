package dev.mutwakil.androidide.actions.build

import dev.mutwakil.androidide.projects.isPluginProject
import dev.mutwakil.androidide.projects.IProjectManager
import android.content.Context
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.mutwakil.androidide.actions.ActionData
import dev.mutwakil.androidide.actions.openApplicationModuleChooser
import dev.mutwakil.androidide.project.AndroidModels
import dev.mutwakil.androidide.projects.api.AndroidModule
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.viewmodel.BuildViewModel
import kotlinx.coroutines.launch

/**
 * @author Akash Yadav
 */
abstract class AbstractModuleAssemblerAction(
    context: Context,
    @StringRes private val labelRes: Int,
    @DrawableRes private val iconRes: Int,
) : AbstractCancellableRunAction(context, labelRes, iconRes) {
    override fun doExec(data: ActionData): Boolean {
        val projectManager = IProjectManager.getInstance()
        if (projectManager.isPluginProject()) {
            // A plugin project has no application id to choose between: build its only module.
            val module = projectManager.getAndroidModules().firstOrNull()
            val variant = module?.getSelectedVariant()
            if (module == null || variant == null) {
                data.requireActivity().flashError(R.string.err_selected_variant_not_found)
                return false
            }
            onModuleSelected(data, module, variant)
            return true
        }

        openApplicationModuleChooser(data) { module ->
            val activity = data.requireActivity()

            val variant =
                module.getSelectedVariant() ?: run {
                    activity.flashError(
                        activity.getString(R.string.err_selected_variant_not_found),
                    )
                    return@openApplicationModuleChooser
                }

            onModuleSelected(data, module, variant)
        }
        return true
    }

    private fun onModuleSelected(
        data: ActionData,
        module: AndroidModule,
        variant: AndroidModels.AndroidVariant,
    ) {
        val activity = data.requireActivity()
        val buildViewModel: BuildViewModel by activity.viewModels()
        actionScope.launch {
            activity.saveAllResult()
        }
        buildViewModel.runQuickBuild(module, variant, launchInDebugMode = false)
    }
}