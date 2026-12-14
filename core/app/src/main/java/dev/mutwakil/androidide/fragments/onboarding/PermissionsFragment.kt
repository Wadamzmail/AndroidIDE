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

package dev.mutwakil.androidide.fragments.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.recyclerview.widget.RecyclerView
import com.github.appintro.SlidePolicy
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.adapters.onboarding.OnboardingPermissionsAdapter
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.models.OnboardingPermissionItem
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.isAtLeastR
import dev.mutwakil.androidide.utils.viewLifecycleScope
import dev.mutwakil.androidide.utils.viewLifecycleScopeOrNull
import dev.mutwakil.androidide.utils.OverlayPermissionGuide
import dev.mutwakil.androidide.utils.PermissionsHelper
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed

/**
 * @author Akash Yadav
 */
class PermissionsFragment : OnboardingMultiActionFragment(), SlidePolicy {

  var adapter: OnboardingPermissionsAdapter? = null

  private val storagePermissionRequestLauncher = registerForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()) {
    onPermissionsUpdated()
  }

  private val settingsTogglePermissionRequestLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()) {
    onPermissionsUpdated()
  }

  private val permissions by lazy {
    getRequiredPermissions(requireContext())
  }

  companion object {
  
   private var awaitingOverlayGrantResult = false

    @JvmStatic
    fun newInstance(context: Context): PermissionsFragment {
      return PermissionsFragment().apply {
        arguments = Bundle().apply {
          putCharSequence(KEY_ONBOARDING_TITLE,
            context.getString(R.string.onboarding_title_permissions))
          putCharSequence(KEY_ONBOARDING_SUBTITLE,
            context.getString(R.string.onboarding_subtitle_permissions))
        }
      }
    }

    @JvmStatic
    fun getRequiredPermissions(context: Context): List<OnboardingPermissionItem> {
      val permissions = mutableListOf<OnboardingPermissionItem>()

      permissions.add(OnboardingPermissionItem(Manifest.permission_group.STORAGE,
        R.string.permission_title_storage, R.string.permission_desc_storage,
        isStoragePermissionGranted(context)))

      permissions.add(OnboardingPermissionItem(Manifest.permission.REQUEST_INSTALL_PACKAGES,
        R.string.permission_title_install_packages, R.string.permission_desc_install_packages,
        canRequestPackageInstalls(context)))
        
      permissions.add(OnboardingPermissionItem(Manifest.permission.SYSTEM_ALERT_WINDOW,
        R.string.permission_title_overlay_window, R.string.permission_desc_overlay_window,
        canDrawOverlays(context)))  

      return permissions
    }
    
    @JvmStatic
    fun canDrawOverlays(context: Context) : Boolean = Settings.canDrawOverlays(context)

    @JvmStatic
    fun areAllPermissionsGranted(context: Context) : Boolean = getRequiredPermissions(context).all { it.isGranted }

    @JvmStatic
    fun isStoragePermissionGranted(context: Context): Boolean {
      if (isAtLeastR()) {
        return Environment.isExternalStorageManager()
      }

      return checkSelfPermission(context,
        Manifest.permission.READ_EXTERNAL_STORAGE) && checkSelfPermission(context,
        Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    @JvmStatic
    fun canRequestPackageInstalls(context: Context): Boolean {
      return context.packageManager.canRequestPackageInstalls()
    }

    @JvmStatic
    fun isPermissionGranted(context: Context, permission: String): Boolean {
      return when (permission) {
        Manifest.permission_group.STORAGE -> isStoragePermissionGranted(context)
        Manifest.permission.REQUEST_INSTALL_PACKAGES -> context.packageManager.canRequestPackageInstalls()
        Manifest.permission.SYSTEM_ALERT_WINDOW -> canDrawOverlays(context)
        else -> checkSelfPermission(context, permission)
      }
    }

    @JvmStatic
    fun checkSelfPermission(context: Context, permission: String): Boolean {
      return ActivityCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
  }

  override fun createAdapter(): RecyclerView.Adapter<*> {
    return OnboardingPermissionsAdapter(permissions,
      this::requestPermission).also { this.adapter = it }
  }

  private fun onPermissionsUpdated() {
    permissions.forEach { it.isGranted = isPermissionGranted(requireContext(), it.permission) }
    recyclerView?.adapter = createAdapter()
    handlePostOverlayPermissionState()
  }
  
  private fun requestOverlayPermission() {
		val state = PermissionsHelper.getOverlayPermissionState(requireContext())

		when (state) {
			PermissionsHelper.OverlayPermissionState.UNSUPPORTED -> {
				flashError(getString(R.string.permission_overlay_unsupported_hint))
			}

			PermissionsHelper.OverlayPermissionState.REQUESTABLE -> {
				awaitingOverlayGrantResult = requestSettingsTogglePermission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
			}

			PermissionsHelper.OverlayPermissionState.GRANTED -> {}
		}
	}
  
  private fun handlePostOverlayPermissionState() {
		if (!awaitingOverlayGrantResult) {
			return
		}
		awaitingOverlayGrantResult = false
		if (PermissionsHelper.canDrawOverlays(requireContext())) {
			return
		}
		flashError(getString(R.string.permission_overlay_restricted_settings_hint))
		openAppInfoSettings()
	}

  private fun requestPermission(permission: String) {
    when (permission) {
      Manifest.permission_group.STORAGE -> requestStoragePermission()
      Manifest.permission.REQUEST_INSTALL_PACKAGES -> requestSettingsTogglePermission(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
      Manifest.permission.SYSTEM_ALERT_WINDOW -> requestOverlayPermission()
    }
  }
  
  private fun requestOverlayPermission() {
		awaitingOverlayGrantResult = requestSettingsTogglePermission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
	}

	private fun openAppInfoSettings() {
		requestSettingsTogglePermission(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
	}

  private fun requestStoragePermission() {
    if (isAtLeastR()) {
      requestSettingsTogglePermission(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
      return
    }

    storagePermissionRequestLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,
      Manifest.permission.WRITE_EXTERNAL_STORAGE))
  }

  private fun requestSettingsTogglePermission(
		action: String,
		setData: Boolean = true,
	): Boolean {
		val intent = Intent(action)
		intent.putExtra(Settings.EXTRA_APP_PACKAGE, BuildInfo.PACKAGE_NAME)
		if (setData) {
			intent.setData(Uri.fromParts("package", BuildInfo.PACKAGE_NAME, null))
		}
		return try {
			settingsTogglePermissionRequestLauncher.launch(intent)
			true
		} catch (err: Throwable) {
			logger.error("Failed to launch settings with intent {}", intent, err)
			flashError(getString(R.string.err_no_activity_to_handle_action, action))
			false
		}
	}

  override val isPolicyRespected: Boolean
    get() = permissions.all { it.isGranted }

  override fun onUserIllegallyRequestedNextPage() {
    activity?.flashError(R.string.msg_grant_permissions)
  }
}