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
package dev.mutwakil.androidide.fragments.sidebar

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.blankj.utilcode.util.SizeUtils
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import dev.mutwakil.androidide.activities.editor.EditorHandlerActivity
import dev.mutwakil.androidide.adapters.FileSearchAdapter
import dev.mutwakil.androidide.databinding.LayoutEditorFileTreeBinding
import dev.mutwakil.androidide.eventbus.events.filetree.FileClickEvent
import dev.mutwakil.androidide.eventbus.events.filetree.FileLongClickEvent
import dev.mutwakil.androidide.eventbus.events.filetree.PluginFilesChangedEvent
import dev.mutwakil.androidide.events.ListProjectFilesRequestEvent
import dev.mutwakil.androidide.events.RevealInFileTreeEvent
import dev.mutwakil.androidide.filetree.FileTreeNode
import dev.mutwakil.androidide.git.GitViewModel
import dev.mutwakil.androidide.git.core.models.ChangeType
import dev.mutwakil.androidide.git.ui.gitColors
import dev.mutwakil.androidide.interfaces.IEditorHandler
import dev.mutwakil.androidide.projects.IProjectManager
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.utils.FileMatch
import dev.mutwakil.androidide.utils.KeyboardUtils
import dev.mutwakil.androidide.utils.doOnApplyWindowInsets
import dev.mutwakil.androidide.utils.flashInfo
import dev.mutwakil.androidide.viewmodel.EditorViewModel
import dev.mutwakil.androidide.viewmodel.FileSearchUiState
import dev.mutwakil.androidide.viewmodel.FileSearchViewModel
import dev.mutwakil.androidide.viewmodel.FileTreeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.greenrobot.eventbus.ThreadMode.MAIN
import java.io.File
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class FileTreeFragment : BottomSheetDialogFragment() {
	private var binding: LayoutEditorFileTreeBinding? = null

	private val viewModel by viewModels<FileTreeViewModel>(ownerProducer = { requireActivity() })
	private val gitViewModel: GitViewModel by activityViewModel()
	private val searchViewModel by viewModels<FileSearchViewModel>()

	/** Git is asked what changed when the tree comes into view, and not with each file that is saved. */
	private val drawerListener =
		object : DrawerLayout.SimpleDrawerListener() {
			override fun onDrawerOpened(drawerView: View) = gitViewModel.refresh()
		}
	private var drawer: DrawerLayout? = null
	private val editorViewModel by activityViewModels<EditorViewModel>()
	private var searchAdapter: FileSearchAdapter? = null

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		if (!EventBus.getDefault().isRegistered(this)) {
			EventBus.getDefault().register(this)
		}

		binding = LayoutEditorFileTreeBinding.inflate(inflater, container, false)
		binding?.root?.doOnApplyWindowInsets { view, insets, _, _ ->
			insets.getInsets(statusBars()).apply { view.updatePadding(top = top + SizeUtils.dp2px(8f)) }
		}
		return binding!!.root
	}

	override fun onViewCreated(
		view: View,
		savedInstanceState: Bundle?,
	) {
		super.onViewCreated(view, savedInstanceState)
		setupSearch()
		setupTree()
		listProjectFiles()
		gitViewModel.refresh()
		drawer = (activity as? EditorHandlerActivity)?.binding?.editorDrawerLayout?.also { it.addDrawerListener(drawerListener) }
	}

	override fun onDestroyView() {
		super.onDestroyView()
		EventBus.getDefault().unregister(this)
		drawer?.removeDrawerListener(drawerListener)
		drawer = null

		binding = null
		searchAdapter = null
	}

	private fun setupSearch() {
		val binding = binding!!
		val adapter = FileSearchAdapter(::openSearchMatch)
		searchAdapter = adapter
		binding.searchResultsList.adapter = adapter
		binding.searchInput.doAfterTextChanged { searchViewModel.onQueryChanged(it?.toString().orEmpty()) }
		binding.searchInput.setOnEditorActionListener { _, actionId, event ->
			val isEnter = actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER
			if (isEnter && event?.action != KeyEvent.ACTION_UP) {
				openFilesForEnter()
			}
			isEnter
		}

		viewLifecycleOwner.lifecycleScope.launch {
			viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
				launch { searchViewModel.isSearchOpen.collect { binding.searchLayout.isVisible = it } }
				launch { editorViewModel.fileSearchRequests.collect { openSearch() } }
				searchViewModel.uiState.collect(::renderSearch)
			}
		}
	}

	/** Whether the file search is open; false while this fragment has no view. */
	val isSearchOpen: Boolean
		get() = binding != null && searchViewModel.isSearchOpen.value

	fun toggleSearch() {
		if (searchViewModel.isSearchOpen.value) closeSearch() else openSearch()
	}

	/** Opens the file search and focuses its input. */
	fun openSearch() {
		val searchInput = binding?.searchInput ?: return
		searchViewModel.openSearch()
		searchInput.post {
			searchInput.requestFocus()
			KeyboardUtils.showSoftInput(searchInput)
		}
	}

	/** Closes the file search and clears its query. */
	fun closeSearch() {
		val searchInput = binding?.searchInput ?: return
		searchViewModel.closeSearch()
		searchInput.text?.clear()
		KeyboardUtils.hideSoftInput(searchInput)
	}

	private fun renderSearch(state: FileSearchUiState) {
		val binding = binding ?: return
		val isSearching = state !is FileSearchUiState.Inactive
		binding.tree.isVisible = !isSearching
		binding.searchResults.isVisible = isSearching

		when (state) {
			FileSearchUiState.Inactive -> {
				searchAdapter?.submitList(emptyList())
			}

			is FileSearchUiState.InvalidPattern -> {
				binding.searchStatus.text = getString(R.string.msg_file_search_invalid_pattern, state.reason)
				searchAdapter?.submitList(emptyList())
			}

			is FileSearchUiState.Results -> {
				binding.searchStatus.text = searchStatus(state)
				searchAdapter?.submitList(state.matches) { binding.searchResultsList.scrollToPosition(0) }
			}
		}
	}

	private fun searchStatus(state: FileSearchUiState.Results): String =
		when {
			state.matches.isEmpty() -> {
				getString(R.string.msg_file_search_no_matches)
			}

			!state.isGlob -> {
				getString(R.string.msg_file_search_enter_opens, state.filesOpenedByEnter.single().name)
			}

			state.exceedsOpenLimit -> {
				getString(
					R.string.msg_file_search_too_many,
					state.matches.size,
					FileSearchUiState.Results.MAX_FILES_OPENED_AT_ONCE,
				)
			}

			else -> {
				resources.getQuantityString(R.plurals.msg_file_search_enter_opens_all, state.matches.size, state.matches.size)
			}
		}

	private fun openFilesForEnter() {
		val state = searchViewModel.uiState.value as? FileSearchUiState.Results ?: return
		openFiles(state.filesOpenedByEnter)
	}

	private fun openSearchMatch(match: FileMatch) {
		val state = searchViewModel.uiState.value as? FileSearchUiState.Results ?: return
		openFiles(listOf(state.fileOf(match)))
	}

	private fun openFiles(files: List<File>) {
		if (files.isEmpty()) {
			return
		}
		KeyboardUtils.hideSoftInput(binding!!.searchInput)
		files.forEach(::postFileClick)
	}

	private fun postFileClick(file: File) {
		val event = FileClickEvent(file)
		event.put(Context::class.java, requireContext())
		EventBus.getDefault().post(event)
	}

	private fun setupTree() {
		val pane = binding!!.tree
		val owner = viewLifecycleOwner
		pane.list.onClick = ::openNode
		pane.list.onLongClick = ::showActionsFor
		pane.onViewChosen = viewModel::show
		pane.onCollapseAll = viewModel::collapseAll
		pane.onLocate = {
			(activity as? IEditorHandler)?.getCurrentEditor()?.file?.let { viewModel.reveal(it, tellIfNotShown = true) }
		}

		viewLifecycleOwner.lifecycleScope.launch {
			viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
				launch { viewModel.view.collect(pane::showView) }
				launch {
					viewModel.loading.collectLatest {
						// Most directories are read before the user could see that they are
						if (it.isNotEmpty()) delay(LOADING_DELAY)
						pane.showLoading(it)
					}
				}
				launch {
					val isDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
					val colors = gitColors(isDark).let { colors -> ChangeType.entries.associateWith { colors.of(it).toArgb() } }
					gitViewModel.changedFiles
						.map { files -> files.mapValues { colors.getValue(it.value) } }
						.flowOn(Dispatchers.Default)
						.collect(pane.list::showColors)
				}
				launch { viewModel.notShown.collect { flashInfo(R.string.file_tree_not_in_view) } }
				// The list can only go to a row that it has
				combine(viewModel.rows, viewModel.revealed) { rows, revealed -> rows to revealed }.collect { (rows, revealed) ->
					pane.showRows(rows) {
						// It can be known before its row comes. A list that is gone by now must not take it from the next one
						if (revealed != null && pane.list.has(revealed) && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && viewModel.takeRevealed(revealed)) {
							pane.list.select(revealed)
							pane.list.scrollTo(revealed)
						}
					}
				}
			}
		}
	}

	private fun openNode(node: FileTreeNode) {
		binding?.tree?.list?.select(node.id)
		if (node.isExpandable) viewModel.toggle(node)
		node.file?.takeIf { it.exists() }?.let(::postFileClick)
	}

	private fun showActionsFor(node: FileTreeNode) {
		val file = node.file ?: return
		binding?.tree?.list?.select(node.id)
		val event = FileLongClickEvent(file)
		event.put(Context::class.java, requireContext())
		event.put(FileTreeNode::class.java, node)
		EventBus.getDefault().post(event)
	}

	@Suppress("unused", "UNUSED_PARAMETER")
	@Subscribe(threadMode = MAIN)
	fun onGetListFilesRequested(event: ListProjectFilesRequestEvent?) {
		if (!isVisible || context == null) {
			return
		}
		listProjectFiles()
	}

	private val pluginRefreshRunnable = Runnable { if (binding != null) listProjectFiles() }

	@Suppress("unused", "UNUSED_PARAMETER")
	@Subscribe(threadMode = MAIN)
	fun onPluginFilesChanged(event: PluginFilesChangedEvent) {
		if (!isVisible || context == null) {
			return
		}
		val root = binding?.root ?: return
		// Debounce bursts of writes into a single refresh.
		root.removeCallbacks(pluginRefreshRunnable)
		root.postDelayed(pluginRefreshRunnable, 300L)
	}

	@Suppress("unused")
	@Subscribe(threadMode = MAIN)
	fun onRevealRequested(event: RevealInFileTreeEvent) = viewModel.reveal(event.file)

	fun listProjectFiles() {
		// Fragment has been destroyed
		if (binding == null) return
		viewModel.open(File(IProjectManager.getInstance().projectDirPath))
	}

	companion object {
		private const val LOADING_DELAY = 150L

		// Should be same as defined in layout/activity_editor.xml
		const val TAG = "editor.fileTree"

		@JvmStatic
		fun newInstance(): FileTreeFragment = FileTreeFragment()
	}
}
