package dev.mutwakil.androidide.di

import dev.mutwakil.androidide.actions.FileActionManager
import dev.mutwakil.androidide.commands.CommandRegistry
import dev.mutwakil.androidide.git.core.GitCredentialsManager
//import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import dev.mutwakil.androidide.editor.language.outline.OutlineProvider
import dev.mutwakil.androidide.editor.language.outline.TreeSitterOutlineProvider
import dev.mutwakil.androidide.shortcuts.DefaultKeymap
import dev.mutwakil.androidide.shortcuts.KeymapFileParser
import dev.mutwakil.androidide.shortcuts.KeymapStore
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.viewmodel.CloneRepositoryViewModel
import dev.mutwakil.androidide.git.GitTaskRunner
import dev.mutwakil.androidide.git.GitViewModel
import java.io.File
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidApplication
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import org.koin.core.module.dsl.viewModel
import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import dev.mutwakil.androidide.viewmodel.MainViewModel
import dev.mutwakil.androidide.viewmodel.OutlineViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.koin.core.qualifier.named
import org.koin.android.ext.koin.androidApplication

/** Qualifier for the process-lifetime [CoroutineScope]; see the binding for why it is named. */
const val APPLICATION_SCOPE = "applicationScope"

val coreModule =
	module {

        single { FileActionManager() }
		 
		viewModel {
            GitViewModel(get(), get())
		}
        viewModel { MainViewModel(get()) }
        viewModel { CloneRepositoryViewModel(get()) }
        single<OutlineProvider> { TreeSitterOutlineProvider(androidContext()) }
		viewModel { OutlineViewModel(get()) }
		
		// Named, because an unqualified single<CoroutineScope> is claimed by type alone: this one
		// instance was serving both the Room database below and EditorHandlerActivity's saveAllAsync,
		// and a second unqualified CoroutineScope added anywhere would silently retarget the save with
		// no compile error and no failing test. Consumers now ask for it by name.
		single<CoroutineScope>(named(APPLICATION_SCOPE)) {
			CoroutineScope(SupervisorJob() + Dispatchers.IO)
		}


        single<CoroutineScope> {
            CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

        single {
            RecentProjectRoomDatabase.getDatabase(androidApplication(), get())
        }

        single {
           get<RecentProjectRoomDatabase>().recentProjectDao()
        }

        single { GitCredentialsManager(get()) }
        single { GitTaskRunner() }

		single {
			KeymapStore(
				{ Environment.ANDROIDIDE_HOME?.let { File(it, "keybindings.json") } },
				DefaultKeymap.layer(),
				KeymapFileParser(CommandRegistry.instance::find),
			)
		}

	}