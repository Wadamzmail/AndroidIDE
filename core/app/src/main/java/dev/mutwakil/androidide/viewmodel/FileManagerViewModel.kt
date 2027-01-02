package dev.mutwakil.androidide.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.mutwakil.androidide.eventbus.events.file.FileRenameEvent
import dev.mutwakil.androidide.git.core.GitRepositoryManager
import dev.mutwakil.androidide.projects.FileManager
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.FileTransfer
import dev.mutwakil.androidide.utils.FileUtils
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import java.io.File

sealed class FileOpResult {
	data class Success(
		val messageRes: Int,
	) : FileOpResult()

	data class Error(
		val messageRes: Int,
	) : FileOpResult()
}

class FileManagerViewModel : ViewModel() {
	// Use a SharedFlow for one-time events like showing a toast.
	private val _operationResult = MutableSharedFlow<FileOpResult>()
	val operationResult = _operationResult.asSharedFlow()

	fun renameFile(
		file: File,
		newName: String,
		context: Context? = null,
		onResult: ((Boolean) -> Unit)? = null,
	) {
		viewModelScope.launch {
			val destFile = File(file.parentFile, newName)
			val renamed =
				withContext(Dispatchers.IO) {
					val result =
						if (file.name.equals(newName, ignoreCase = true)) {
							val uniqueSuffix = System.currentTimeMillis()
							val tempFile = File(file.parentFile, "$newName-$uniqueSuffix.cotg")
							if (file.renameTo(tempFile)) {
								tempFile.renameTo(destFile).also { success ->
									if (!success) {
										tempFile.renameTo(file)
									}
								}
							} else {
								false
							}
						} else {
							FileUtils.rename(file, newName)
						}

					if (result) {
						try {
							val projectDirPath = IProjectManager.getInstance().projectDirPath
							if (projectDirPath.isNotBlank()) {
								val projectDir = File(projectDirPath)
								if (File(projectDir, ".git").exists()) {
									GitRepositoryManager.openRepository(projectDir)?.use { repo ->
										repo.renamePath(file, destFile)
									}
								}
							}
						} catch (e: Exception) {
							Log.w("FileManagerViewModel", "Failed to update git for rename", e)
						}
					}
					result
				}

			if (renamed) {
				// Notify system of the rename
				val renameEvent = FileRenameEvent(file, File(file.parent, newName))
				if (context != null) {
					renameEvent.put(Context::class.java, context)
				}
				FileManager.onFileRenamed(renameEvent)
				EventBus.getDefault().post(renameEvent)
				_operationResult.emit(FileOpResult.Success(R.string.renamed))
			} else {
				_operationResult.emit(FileOpResult.Error(R.string.rename_failed))
			}
			onResult?.invoke(renamed)
		}
	}

	/**
	 * Copies or moves [source] into [directory].
	 *
	 * @param opened The files that are open in editors, which go on with them where they are then.
	 * @param onDone Gets where the file is now.
	 */
	fun transfer(
		source: File,
		directory: File,
		isMoved: Boolean,
		opened: List<File>,
		context: Context?,
		onDone: (File) -> Unit,
	) {
		viewModelScope.launch {
			val target =
				try {
					withContext(Dispatchers.IO) { if (isMoved) FileTransfer.move(source, directory) else FileTransfer.copy(source, directory) }
				} catch (e: IOException) {
					Log.w("FileManagerViewModel", "Failed to put $source into $directory", e)
					_operationResult.emit(FileOpResult.Error(if (e is FileAlreadyExistsException) R.string.file_tree_name_taken else R.string.file_tree_paste_failed))
					return@launch
				}
			if (isMoved && target != source) {
				// Git and the language servers take a directory whole, and the editors only know their own files
				val inside = opened.filter { it != source && it.startsWith(source) }.map { it to File(target, it.relativeTo(source).path) }
				for ((old, new) in listOf(source to target) + inside) {
					val event = FileRenameEvent(old, new)
					if (context != null) event.put(Context::class.java, context)
					FileManager.onFileRenamed(event)
					EventBus.getDefault().post(event)
				}
			}
			onDone(target)
		}
	}
}
