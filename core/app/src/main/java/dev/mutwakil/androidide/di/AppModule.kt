package dev.mutwakil.androidide.di

import dev.mutwakil.androidide.actions.FileActionManager
import dev.mutwakil.androidide.git.core.GitCredentialsManager
//import dev.mutwakil.androidide.roomData.recentproject.RecentProjectRoomDatabase
import dev.mutwakil.androidide.editor.language.outline.OutlineProvider
import dev.mutwakil.androidide.editor.language.outline.TreeSitterOutlineProvider
import dev.mutwakil.androidide.viewmodel.CloneRepositoryViewModel
import dev.mutwakil.androidide.viewmodel.GitBottomSheetViewModel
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
import org.koin.android.ext.koin.androidApplication

val coreModule =
	module {

        single { FileActionManager() }
		 
		viewModel {
            GitBottomSheetViewModel(get())
		}
        viewModel { MainViewModel(get()) }
        viewModel { CloneRepositoryViewModel(get()) }
        single<OutlineProvider> { TreeSitterOutlineProvider(androidContext()) }
		viewModel { OutlineViewModel(get()) }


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

	}