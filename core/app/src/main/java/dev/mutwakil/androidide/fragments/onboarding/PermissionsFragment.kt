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
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.RecyclerView
import com.github.appintro.SlidePolicy
import com.github.appintro.SlideSelectionListener
import com.google.android.material.button.MaterialButton
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.activities.OnboardingActivity
import dev.mutwakil.androidide.adapters.onboarding.OnboardingPermissionsAdapter
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.buildinfo.BuildInfo
import dev.mutwakil.androidide.tasks.doAsyncWithProgress
import dev.mutwakil.androidide.utils.DialogUtils
import dev.mutwakil.androidide.utils.OverlayPermissionGuide
import dev.mutwakil.androidide.utils.PermissionsHelper
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.utils.isAtLeastR
import dev.mutwakil.androidide.utils.isTestMode
import dev.mutwakil.androidide.utils.viewLifecycleScope
import dev.mutwakil.androidide.utils.viewLifecycleScopeOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * @author Akash Yadav
 */
class PermissionsFragment :
	OnboardingMultiActionFragment(),
	SlidePolicy {
	var adapter: OnboardingPermissionsAdapter? = null

	private val storagePermissionRequestLauncher =
		registerForActivityResult(
			ActivityResultContracts.RequestMultiplePermissions(),
		) {
			onPermissionsUpdated()
		}

	private val settingsTogglePermissionRequestLauncher =
		registerForActivityResult(
			ActivityResultContracts.StartActivityForResult(),
		) {
			onPermissionsUpdated()
		}

	private val permissions by lazy {
		PermissionsHelper.getRequiredPermissions(requireContext())
	}

	private var privacyDialog: AlertDialog? = null
	private var consentResolutionJob: Job? = null

	companion object {
		private val logger = LoggerFactory.getLogger(PermissionsFragment::class.java)

		private var awaitingOverlayGrantResult = false

		@JvmStatic
		fun newInstance(context: Context): PermissionsFragment =
			PermissionsFragment().apply {
				arguments =
					Bundle().apply {
						putCharSequence(
							KEY_ONBOARDING_TITLE,
							context.getString(R.string.onboarding_title_permissions),
						)
						putCharSequence(
							KEY_ONBOARDING_SUBTITLE,
							context.getString(R.string.onboarding_subtitle_permissions),
						)
					}
			}
	}

	override fun createAdapter(): RecyclerView.Adapter<*> =
		OnboardingPermissionsAdapter(
			permissions,
			this::requestPermission,
		).also { this.adapter = it }

	private fun onPermissionsUpdated() {
		permissions.forEach { it.isGranted = PermissionsHelper.isPermissionGranted(requireContext(), it.permission) }
		recyclerView?.adapter = createAdapter()
		handlePostOverlayPermissionState()
	}

	private fun handlePostOverlayPermissionState() {
		if (!awaitingOverlayGrantResult) {
			return
		}
		awaitingOverlayGrantResult = false

		viewLifecycleScope.launch {
			viewLifecycleOwner.withResumed {
				if (!PermissionsHelper.canDrawOverlays(requireContext())) {
					OverlayPermissionGuide.showRestrictedSettingsDialog(requireContext())
				}
			}
		}
	}

	private fun requestPermission(permission: String) {
		when (permission) {
			Manifest.permission_group.STORAGE -> {
				requestStoragePermission()
			}

			Manifest.permission.REQUEST_INSTALL_PACKAGES -> {
				requestSettingsTogglePermission(
					Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
				)
			}

			Manifest.permission.SYSTEM_ALERT_WINDOW -> {
				requestOverlayPermission()
			}

			Manifest.permission.POST_NOTIFICATIONS -> {
				requestSettingsTogglePermission(
					Settings.ACTION_APP_NOTIFICATION_SETTINGS,
					setData = false,
				)
			}
		}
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

	private fun requestStoragePermission() {
		if (isAtLeastR()) {
			requestSettingsTogglePermission(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
			return
		}

		storagePermissionRequestLauncher.launch(
			arrayOf(
				Manifest.permission.READ_EXTERNAL_STORAGE,
				Manifest.permission.WRITE_EXTERNAL_STORAGE,
			),
		)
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
		get() = permissions.all { it.isOptional || it.isGranted }

	override fun onUserIllegallyRequestedNextPage() {
		if (!permissions.all { it.isOptional || it.isGranted }) {
			activity?.flashError(R.string.msg_grant_permissions)
		}
	}
}
