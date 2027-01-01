package dev.mutwakil.androidide.git

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.core.content.getSystemService
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.mutwakil.androidide.R
import dev.mutwakil.androidide.activities.PreferencesActivity
import dev.mutwakil.androidide.activities.editor.EditorHandlerActivity
import dev.mutwakil.androidide.events.ListProjectFilesRequestEvent
import dev.mutwakil.androidide.git.core.GitCredentialsManager
import dev.mutwakil.androidide.git.ui.GitHost
import dev.mutwakil.androidide.git.ui.GitTheme
import dev.mutwakil.androidide.git.ui.GitToolWindow
import dev.mutwakil.androidide.interfaces.IEditorHandler
import dev.mutwakil.androidide.preferences.internal.GitPreferences
import dev.mutwakil.androidide.utils.IntentUtils
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import dev.mutwakil.androidide.viewmodel.BottomSheetViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException

/** Shows the git tool window in the bottom sheet of the editor. */
class GitToolWindowFragment :
	Fragment(),
	GitHost {
	private companion object {
		val log = LoggerFactory.getLogger(GitToolWindowFragment::class.java)
	}

	private val viewModel: GitViewModel by activityViewModel()
	private val bottomSheet: BottomSheetViewModel by activityViewModel()
	private val credentials: GitCredentialsManager by inject()

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View =
		ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				GitTheme {
					// The sheet moves with a scroll only once the lists are at their end
					GitToolWindow(viewModel, this@GitToolWindowFragment, Modifier.nestedScroll(rememberNestedScrollInteropConnection()))
				}
			}
		}

	override fun onViewCreated(
		view: View,
		savedInstanceState: Bundle?,
	) {
		super.onViewCreated(view, savedInstanceState)
		connect(requireActivity())
		viewLifecycleOwner.lifecycleScope.launch {
			viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect(::show) }
		}
	}

	override fun onResume() {
		super.onResume()
		viewModel.refresh()
	}

	/**
	 * Lets operations save the open files of [editor], and reads those again that they changed. It is not tied to
	 * this view, as an operation can go on or wait for another one while the sheet shows something else.
	 */
	private fun connect(editor: FragmentActivity) {
		val viewModel = viewModel
		if ((viewModel.saveFiles as? OpenFiles)?.editor === editor) return
		val files = OpenFiles(editor)
		viewModel.saveFiles = files
		editor.lifecycleScope.launch {
			editor.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.filesChanged.collect { files.reload() } }
		}
		editor.lifecycle.addObserver(
			object : DefaultLifecycleObserver {
				override fun onDestroy(owner: LifecycleOwner) {
					// The next one saves its own. If there is none, nothing is left to save
					if (!editor.isFinishing && viewModel.saveFiles === files) viewModel.saveFiles = null
				}
			},
		)
	}

	/** The files that are open in an [editor]. Invoking it saves them, and returns whether all are on the disk. */
	private class OpenFiles(
		val editor: FragmentActivity,
	) : suspend () -> Boolean {
		override suspend fun invoke(): Boolean =
			withContext(Dispatchers.Main) {
				if (editor.isDestroyed) return@withContext editor.isFinishing
				val handler = editor as? IEditorHandler ?: return@withContext true
				if (!handler.hasUnsavedWritableFiles()) return@withContext true
				try {
					// Whether files were written is only known from what is left to be
					handler.saveAll(notify = false)
					!handler.hasUnsavedWritableFiles()
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					log.error("Failed to save the open files", e)
					false
				}
			}

		fun reload() {
			(editor as? EditorHandlerActivity)?.checkForExternalFileChanges(ignoreTimes = true)
			EventBus.getDefault().post(ListProjectFilesRequestEvent())
		}
	}

	private suspend fun show(event: GitEvent) {
		when (event) {
			is GitEvent.Message -> flashSuccess(event.text.get(requireContext()))
			is GitEvent.SharePatch -> sharePatch(event)
		}
	}

	private suspend fun sharePatch(event: GitEvent.SharePatch) {
		val context = requireContext()
		try {
			val file =
				withContext(Dispatchers.IO) {
					val name = event.name.replace(Regex("[^A-Za-z0-9._-]"), "-")
					File(context.cacheDir, "patches/$name").apply {
						parentFile?.mkdirs()
						writeBytes(event.patch)
					}
				}
			IntentUtils.shareFile(context, file, "text/plain")
		} catch (e: IOException) {
			log.error("Failed to write the patch", e)
			flashError(e.message)
		}
	}

	override val currentFile: File?
		get() = (activity as? IEditorHandler)?.getCurrentEditor()?.file

	override val watermark: String?
		get() = if (GitPreferences.shouldAddGlobalCommitWatermark) getString(R.string.made_with_code_on_the_go) else null

	override fun openFile(file: File) {
		(activity as? IEditorHandler)?.openFile(file)
		bottomSheet.setSheetState(BottomSheetBehavior.STATE_COLLAPSED)
	}

	override fun openGitPreferences() = startActivity(Intent(requireContext(), PreferencesActivity::class.java))

	override fun copy(text: String) {
		requireContext().getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("git", text))
		flashSuccess(getString(R.string.copied))
	}

	override fun clearCredentials() {
		credentials.clearCredentials()
		flashSuccess(getString(R.string.git_credentials_cleared))
	}
}
