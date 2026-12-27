package dev.mutwakil.androidide.di

import android.os.Environment as AndroidEnvironment
import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.preferences.internal.BuildPreferences
import dev.mutwakil.androidide.repositories.PluginRepository
import dev.mutwakil.androidide.repositories.PluginRepositoryImpl
import dev.mutwakil.androidide.repositories.TemplateRepository
import dev.mutwakil.androidide.utils.AndroidConnectivityObserver
import dev.mutwakil.androidide.utils.ConnectivityObserver
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel
import dev.mutwakil.androidide.viewmodels.TemplateManagerViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import java.io.File

/** Koin module for the plugins and the templates they and the user install. */
val pluginModule =
	module {
		single<PluginRepository> {
			PluginRepositoryImpl(
				pluginManagerProvider = { IDEApplication.getPluginManager() },
				pluginsDir = File(IDEApplication.cachedFilesDir, "plugins"),
			)
		}

		single<ConnectivityObserver> {
			AndroidConnectivityObserver(androidContext())
		}

		single {
			TemplateRepository(
				templatesDir = { Environment.TEMPLATES_DIR },
				downloadsDir = AndroidEnvironment.getExternalStoragePublicDirectory(AndroidEnvironment.DIRECTORY_DOWNLOADS),
			)
		}

		viewModel { TemplateManagerViewModel(get()) }

		viewModel {
			PluginManagerViewModel(
				pluginRepository = get(),
				contentResolver = androidContext().contentResolver,
				filesDir = IDEApplication.cachedFilesDir,
				connectivityObserver = get(),
				isOfflineModeEnabled = { BuildPreferences.isOfflineEnabled },
			)
		}
	}
