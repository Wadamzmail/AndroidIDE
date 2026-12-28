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

package dev.mutwakil.androidide.preferences

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.Formatter
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.app.configuration.IJdkDistributionProvider
import dev.mutwakil.androidide.models.JdkDistribution
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.BUILD_CPU_CORES
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.CUSTOM_GRADLE_INSTALLATION
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.GRADLE_CLEAR_CACHE
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.GRADLE_COMMANDS
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.LAUNCH_APP_AFTER_INSTALL
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.PREF_JAVA_HOME
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.buildCpuCores
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.gradleInstallationDir
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isBuildCacheEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isDebugEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isInfoEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.DOWNLOAD_LIBRARY_SOURCES
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isLibrarySourcesDownloadEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isOfflineEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isScanEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isStacktraceEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isWarningModeAllEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.javaHome
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.launchAppAfterInstall
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isGradleAutoTuneEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.GRADLE_AUTO_TUNE
import dev.mutwakil.androidide.resources.R.drawable
import dev.mutwakil.androidide.resources.R.string
import dev.mutwakil.androidide.sdk.SdkSourcePackage
import dev.mutwakil.androidide.sdk.SdkSources
import dev.mutwakil.androidide.services.SdkSourcesDownloadService
import dev.mutwakil.androidide.services.builder.BuildCpuCores
import dev.mutwakil.androidide.tasks.executeAsync
import dev.mutwakil.androidide.utils.DialogUtils
import dev.mutwakil.androidide.utils.Environment.GRADLE_USER_HOME
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import kotlinx.parcelize.Parcelize
import java.io.File
import kotlin.reflect.KMutableProperty0
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.isDependenciesUpdaterEnabled
import dev.mutwakil.androidide.preferences.internal.BuildPreferences.DEPENDENCIES_UPDATER

@Parcelize
class BuildAndRunPreferences(
override val key: String = "idepref_build_n_run",
override val title: Int = string.idepref_build_title,
override val summary: Int? = string.idepref_buildnrun_summary,
override val children: List<IPreference> = mutableListOf(),
) : IPreferenceScreen() {

init {
	addPreference(GradleOptions())
	addPreference(RunOptions())
}
}

@Parcelize
private class DependenciesUpdater(
	override val key: String = DEPENDENCIES_UPDATER,
	override val title: Int = R.string.idepref_dependencies_updater_title,
	override val summary: Int? = R.string.idepref_dependencies_updater_summary,
	override val icon: Int? = R.drawable.ic_update,
) :
	SwitchPreference(
		setValue = ::isDependenciesUpdaterEnabled::set,
		getValue = ::isDependenciesUpdaterEnabled::get,
	)

@Parcelize
private class GradleAutoTune(
	override val key: String = GRADLE_AUTO_TUNE,
	override val title: Int = R.string.idepref_gradle_auto_tune_title,
	override val summary: Int? = R.string.idepref_gradle_auto_tune_summary,
	override val icon: Int? = R.drawable.ic_speed,
) :
	SwitchPreference(
		setValue = ::isGradleAutoTuneEnabled::set,
		getValue = ::isGradleAutoTuneEnabled::get,
	)

@Parcelize
private class LibrarySourcesDownload(
	override val key: String = DOWNLOAD_LIBRARY_SOURCES,
	override val title: Int = R.string.idepref_download_library_sources_title,
	override val summary: Int? = R.string.idepref_download_library_sources_summary,
	override val icon: Int? = R.drawable.ic_docs,
) :
	SwitchPreference(
		setValue = ::isLibrarySourcesDownloadEnabled::set,
		getValue = ::isLibrarySourcesDownloadEnabled::get,
	)

@Parcelize
private class SdkSourcesDownload(
	override val key: String = "idepref_build_downloadSdkSources",
	override val title: Int = R.string.title_download_sdk_sources,
	override val summary: Int? = R.string.idepref_download_sdk_sources_summary,
	override val icon: Int? = R.drawable.ic_download,
) : SimplePreference() {
	override fun onPreferenceClick(preference: Preference): Boolean {
		val context = preference.context
		// Asking the repository twice would show the dialog twice.
		preference.isEnabled = false
		executeAsync({ runCatching { SdkSources.ofDevice().findMissing() } }) { result ->
			preference.isEnabled = true
			// The screen can be closed or rotated by now.
			val activity = context.findActivity() ?: return@executeAsync
			if (activity.isFinishing || activity.isDestroyed) return@executeAsync
			val packages = result?.getOrNull()
			when {
				packages == null -> flashError(string.msg_sdk_sources_unreachable)
				packages.isEmpty() -> flashSuccess(string.msg_sdk_sources_none)
				else -> choose(context, packages)
			}
		}
		return true
	}

	private fun choose(
		context: Context,
		packages: List<SdkSourcePackage>,
	) {
		var selected = 0
		val labels = packages.map { "${it.platform} (${Formatter.formatShortFileSize(context, it.size)})" }
		DialogUtils
			.newMaterialDialogBuilder(context)
			.setTitle(title)
			.setSingleChoiceItems(labels.toTypedArray(), selected) { _, position -> selected = position }
			.setPositiveButton(android.R.string.ok) { _, _ -> confirm(context, packages[selected], labels[selected]) }
			.setNegativeButton(string.cancel, null)
			.show()
	}

	private fun confirm(
		context: Context,
		source: SdkSourcePackage,
		label: String,
	) {
		DialogUtils
			.newMaterialDialogBuilder(context)
			.setTitle(label)
			.setMessage(string.msg_sdk_sources_confirm)
			.setPositiveButton(string.download) { _, _ -> SdkSourcesDownloadService.start(context, source) }
			.setNegativeButton(string.cancel, null)
			.show()
	}

	private tailrec fun Context.findActivity(): Activity? =
		when (this) {
			is Activity -> this
			is ContextWrapper -> baseContext.findActivity()
			else -> null
		}
}

@Parcelize
private class GradleOptions(
override val key: String = "idepref_build_gradle",
override val title: Int = string.gradle,
override val children: List<IPreference> = mutableListOf(),
) : IPreferenceGroup() {

init {
	addPreference(DependenciesUpdater())
	addPreference(GradleAutoTune())
	addPreference(LibrarySourcesDownload())
	addPreference(SdkSourcesDownload())
	addPreference(GradleCommands())
	addPreference(CpuCores())
	addPreference(GradleDistrubution())
	addPreference(GradleJDKVersionPreference())
	addPreference(GradleClearCache())
}
}

@Parcelize
private class GradleCommands(
override val key: String = GRADLE_COMMANDS,
override val title: Int = string.idepref_build_customgradlecommands_title,
override val summary: Int? = string.idepref_build_customgradlecommands_summary,
override val icon: Int? = drawable.ic_bash_commands,
) : PropertyBasedMultiChoicePreference() {

override fun getProperties(): Map<String, KMutableProperty0<Boolean>> {
	return linkedMapOf(
	"--stacktrace" to ::isStacktraceEnabled,
	"--info" to ::isInfoEnabled,
	"--debug" to ::isDebugEnabled,
	"--scan" to ::isScanEnabled,
	"--warning-mode all" to ::isWarningModeAllEnabled,
	"--build-cache" to ::isBuildCacheEnabled,
	"--offline" to ::isOfflineEnabled,
	)
}
}

@Parcelize
private class CpuCores(
	override val key: String = BUILD_CPU_CORES,
	override val title: Int = string.idepref_build_cpuCores_title,
	override val summary: Int? = string.idepref_build_cpuCores_summary,
	override val icon: Int? = drawable.ic_tune,
) : SingleChoicePreference() {
	override fun getEntries(preference: Preference): Array<PreferenceChoices.Entry> {
		val current = BuildCpuCores.limit() ?: BuildCpuCores.ALL
		return BuildCpuCores
			.choices()
			.map { PreferenceChoices.Entry(BuildCpuCores.label(preference.context, it), it == current, it) }
			.toTypedArray()
	}

	override fun onChoiceConfirmed(
		preference: Preference,
		entry: PreferenceChoices.Entry?,
		position: Int,
	) {
		buildCpuCores = entry?.data as Int? ?: return
	}
}

@Parcelize
private class GradleDistrubution(
override val key: String = CUSTOM_GRADLE_INSTALLATION,
override val title: Int = string.idepref_title_customGradleInstallation,
override val summary: Int? = string.idepref_msg_customGradleInstallation,
override val icon: Int? = drawable.ic_gradle,
) : EditTextPreference() {

override fun onPreferenceChanged(preference: Preference, newValue: Any?): Boolean {
	gradleInstallationDir = newValue as String? ?: ""
	return true
}

override fun onConfigureTextInput(input: TextInputLayout) {
	input.setStartIconDrawable(drawable.ic_gradle)
	input.setHint(string.msg_gradle_installation_path)
	input.helperText = input.context.getString(string.msg_gradle_installation_input_help)
	input.isCounterEnabled = false
	input.editText!!.setText(gradleInstallationDir)
}
}

@Parcelize
private class GradleClearCache(
override val key: String = GRADLE_CLEAR_CACHE,
override val title: Int = string.idepref_build_clearCache_title,
override val summary: Int? = string.idepref_build_clearCache_summary,
override val icon: Int? = drawable.ic_delete,
override val dialogMessage: Int? = string.msg_clear_cache
) : DialogPreference() {

override fun onConfigureDialog(preference: Preference, dialog: MaterialAlertDialogBuilder) {
	super.onConfigureDialog(preference, dialog)
	dialog.setPositiveButton(string.yes) { dlg, _ ->
	dlg.dismiss()
	executeAsync(callable = this::deleteCaches) {
		if (it == true) {
		flashSuccess(string.deleted)
		} else {
		flashError(string.delete_failed)
		}
	}
	}
	dialog.setNegativeButton(string.no) { dlg, _ -> dlg.dismiss() }
}

private fun deleteCaches(): Boolean {
	val caches = File(GRADLE_USER_HOME, "caches")
	if (caches.exists()) {
	return caches.deleteRecursively()
	}
	return false
}
}

@Parcelize
private class RunOptions(
override val key: String = "ide.build.runOptions",
override val title: Int = R.string.title_run_options,
override val children: List<IPreference> = mutableListOf()
) : IPreferenceGroup() {

init {
	addPreference(LaunchAppAfterInstall())
}
}

@Parcelize
private class LaunchAppAfterInstall(
override val key: String = LAUNCH_APP_AFTER_INSTALL,
override val title: Int = R.string.idepref_launchAppAfterInstall_title,
override val summary: Int? = R.string.idepref_launchAppAfterInstall_summary,
override val icon: Int? = drawable.ic_open_external
) :
SwitchPreference(setValue = ::launchAppAfterInstall::set, getValue = ::launchAppAfterInstall::get)

@Parcelize
class GradleJDKVersionPreference(
override val key: String = PREF_JAVA_HOME,
override val title: Int = R.string.idepref_jdkVersion_title,
override val icon: Int? = R.drawable.ic_language_java,
) : SingleChoicePreference() {

override fun getEntries(preference: Preference): Array<PreferenceChoices.Entry> {
	val distributions = IJdkDistributionProvider.getInstance().installedDistributions
	check(distributions.isNotEmpty()) {
	"No JDK installations are available."
	}

	return distributions.map { dist ->
	PreferenceChoices.Entry(dist.javaVersion, javaHome == dist.javaHome, dist)
	}.toTypedArray()
}

override fun onChoiceConfirmed(
	preference: Preference,
	entry: PreferenceChoices.Entry?,
	position: Int
) {
	super.onChoiceConfirmed(preference, entry, position)
	javaHome = (entry?.data as? JdkDistribution?)?.javaHome ?: ""
	updatePreference(preference)
}

override fun onCreatePreference(context: Context): Preference {
	return super.onCreatePreference(context).also { preference ->
	updatePreference(preference)
	}
}

private fun updatePreference(preference: Preference) {
	val jdkDistProvider = IJdkDistributionProvider.getInstance()
	val javaVersion = jdkDistProvider.forJavaHome(javaHome)?.javaVersion
	?: "<unknown>"

	preference.summary = preference.context.getString(R.string.idepref_jdkVersion_summary,
	javaVersion)
	preference.isEnabled = jdkDistProvider.installedDistributions.size > 1
}
}
