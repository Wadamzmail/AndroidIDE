package dev.mutwakil.androidide.di

import dev.mutwakil.androidide.app.IDEApplication
import dev.mutwakil.androidide.preferences.internal.BuildPreferences
import dev.mutwakil.androidide.repositories.PluginRepository
import dev.mutwakil.androidide.repositories.PluginRepositoryImpl
import dev.mutwakil.androidide.utils.AndroidConnectivityObserver
import dev.mutwakil.androidide.utils.ConnectivityObserver
import dev.mutwakil.androidide.viewmodels.PluginManagerViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import java.io.File

/** Koin module for plugin-related dependencies. */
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
