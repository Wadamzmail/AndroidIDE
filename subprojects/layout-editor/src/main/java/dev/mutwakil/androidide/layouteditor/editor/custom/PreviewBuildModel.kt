package dev.mutwakil.androidide.layouteditor.editor.custom

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Runs a [PreviewBuild] and loads what it built, also while the editor is created again, such as on a rotation. */
internal class PreviewBuildModel(
	application: Application,
) : AndroidViewModel(application) {
	class Finished(
		val layoutFile: File,
		val isSuccessful: Boolean,
	)

	private val mutableRunning = MutableStateFlow<PreviewBuild?>(null)
	private val mutableFinished = MutableStateFlow<Finished?>(null)

	val running: StateFlow<PreviewBuild?> = mutableRunning

	/** The build that ended last, until [consumeFinished] is called. A cancelled one is not among them. */
	val finished: StateFlow<Finished?> = mutableFinished

	fun start(
		layoutFile: File,
		build: PreviewBuild,
	) {
		if (mutableRunning.value != null) return
		mutableRunning.value = build
		viewModelScope.launch {
			try {
				val result = build.buildViews()
				if (result is PreviewBuild.Result.Success) {
					withContext(Dispatchers.IO) { ProjectViews.prepare(getApplication(), layoutFile, result) }
				}
				if (result != PreviewBuild.Result.Cancelled) {
					mutableFinished.value = Finished(layoutFile, result is PreviewBuild.Result.Success)
				}
			} finally {
				// After a cancel, another one may have been started.
				if (mutableRunning.value === build) mutableRunning.value = null
			}
		}
	}

	fun cancel() {
		mutableRunning.value?.cancel()
		mutableRunning.value = null
	}

	fun consumeFinished() {
		mutableFinished.value = null
	}
}
