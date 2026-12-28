package dev.mutwakil.androidide.viewmodels

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.mutwakil.androidide.repositories.TemplateArchive
import dev.mutwakil.androidide.repositories.TemplateRepository
import dev.mutwakil.androidide.resources.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The Templates tab of the add-ons manager. */
class TemplateManagerViewModel(
	private val repository: TemplateRepository,
) : ViewModel() {
	/** What happened to [name], to be told once. */
	class Message(
		@param:StringRes @get:StringRes val text: Int,
		val name: String,
		val isError: Boolean,
	)

	private val _archives = MutableStateFlow<List<TemplateArchive>?>(null)

	/** Null until the first scan is done. */
	val archives: StateFlow<List<TemplateArchive>?> = _archives.asStateFlow()

	private val _messages = Channel<Message>(Channel.BUFFERED)
	val messages = _messages.receiveAsFlow()

	private var scan: Job? = null

	/** A later scan replaces an earlier one, which could otherwise end last with the older list. */
	fun refresh() {
		scan?.cancel()
		scan = viewModelScope.launch { _archives.value = repository.list() }
	}

	fun uninstall(archive: TemplateArchive) {
		viewModelScope.launch {
			val name = archive.file.nameWithoutExtension
			val message =
				if (repository.uninstall(archive)) {
					Message(R.string.msg_template_uninstalled, name, isError = false)
				} else {
					Message(R.string.msg_template_uninstall_failed, name, isError = true)
				}
			_messages.send(message)
			refresh()
		}
	}
}
