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

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import androidx.core.os.BundleCompat
import dev.mutwakil.androidide.services.InstallationResultReceiver
import org.slf4j.LoggerFactory

/**
 * Handles result of APK installation.
 *
 * @author Akash Yadav
 */
object InstallationResultHandler {
	private val log = LoggerFactory.getLogger(InstallationResultHandler::class.java)

	/** EXTRA_STATUS default; 0 would read a missing status as STATUS_SUCCESS. */
	private const val STATUS_MISSING = Int.MIN_VALUE

	@JvmStatic
	fun onResult(
		context: Activity?,
		intent: Intent?,
	): InstallationOutcome {
		if (context == null || intent == null || intent.action != InstallationResultReceiver.ACTION_INSTALL_STATUS) {
			log.warn("Invalid broadcast received. action={}", intent?.action)
			return InstallationOutcome.NoAction
		}

		log.debug("onResult: intent={}, intent.extras={}", intent, intent.extras)

		val extras =
			intent.extras
				?: run {
					log.warn("Invalid intent received in broadcast")
					return InstallationOutcome.NoAction
				}

		val packageName = extras.getString(PackageInstaller.EXTRA_PACKAGE_NAME)
		val status = extras.getInt(PackageInstaller.EXTRA_STATUS, STATUS_MISSING)
		val message = extras.getString(PackageInstaller.EXTRA_STATUS_MESSAGE)

		return when (status) {
			PackageInstaller.STATUS_PENDING_USER_ACTION -> {
				val confirm = BundleCompat.getParcelable(extras, Intent.EXTRA_INTENT, Intent::class.java)
				if (confirm == null) {
					log.error("PENDING_USER_ACTION without a confirmation intent: extras={}", extras)
					InstallationOutcome.Failure.Unknown
				} else {
					confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
					log.debug("startingActivity: intent={}, intent.extras={}", confirm, confirm.extras)
					context.startActivity(confirm)
					InstallationOutcome.NoAction
				}
			}

			PackageInstaller.STATUS_SUCCESS -> {
				success(packageName)
			}

			else -> {
				log.error("Package installation failed with status code {} and message {}", status, message)
				failureFor(status, packageName)
			}
		}
	}

	private fun success(packageName: String?): InstallationOutcome {
		if (packageName.isNullOrBlank()) {
			log.warn("Package installed, but the broadcast carried no package name to launch")
			return InstallationOutcome.NoAction
		}
		log.info("Package {} installed successfully", packageName)
		return InstallationOutcome.Success(packageName)
	}

	// STATUS_FAILURE_TIMEOUT is a compile-time constant; platforms that predate it never send it.
	@SuppressLint("InlinedApi")
	private fun failureFor(
		status: Int,
		packageName: String?,
	): InstallationOutcome.Failure =
		when (status) {
			PackageInstaller.STATUS_FAILURE_ABORTED -> {
				InstallationOutcome.Failure.Aborted
			}

			PackageInstaller.STATUS_FAILURE_BLOCKED -> {
				InstallationOutcome.Failure.Blocked
			}

			PackageInstaller.STATUS_FAILURE_CONFLICT -> {
				InstallationOutcome.Failure.Conflict(packageName?.takeIf { it.isNotBlank() })
			}

			PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
				InstallationOutcome.Failure.Incompatible
			}

			PackageInstaller.STATUS_FAILURE_INVALID -> {
				InstallationOutcome.Failure.Invalid
			}

			PackageInstaller.STATUS_FAILURE_STORAGE -> {
				InstallationOutcome.Failure.Storage
			}

			PackageInstaller.STATUS_FAILURE_TIMEOUT -> {
				InstallationOutcome.Failure.Timeout
			}

			// STATUS_FAILURE, a missing status, and any code newer than this build.
			else -> {
				InstallationOutcome.Failure.Unknown
			}
		}

	@JvmStatic
	fun createUninstallIntent(packageName: String): Intent = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null))
}
