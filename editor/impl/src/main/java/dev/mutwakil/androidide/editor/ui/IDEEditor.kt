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

package dev.mutwakil.androidide.editor.ui

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import com.blankj.utilcode.util.FileUtils
import com.blankj.utilcode.util.SizeUtils
import com.itsaky.androidide.editor.utils.getOperatorRangeAt
import dev.mutwakil.androidide.editor.R.string
import dev.mutwakil.androidide.editor.adapters.CompletionListAdapter
import dev.mutwakil.androidide.editor.api.IEditor
import dev.mutwakil.androidide.editor.api.ILspEditor
import dev.mutwakil.androidide.editor.language.IDELanguage
import dev.mutwakil.androidide.editor.language.cpp.CppLanguage
import dev.mutwakil.androidide.editor.language.groovy.GroovyLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TreeSitterLanguageProvider
import dev.mutwakil.androidide.editor.schemes.IDEColorScheme
import dev.mutwakil.androidide.editor.schemes.IDEColorSchemeProvider
import dev.mutwakil.androidide.editor.snippets.AbstractSnippetVariableResolver
import dev.mutwakil.androidide.editor.snippets.FileVariableResolver
import dev.mutwakil.androidide.editor.snippets.WorkspaceVariableResolver
import dev.mutwakil.androidide.editor.ui.IDEEditor.Companion.LARGE_FILE_LINE_THRESHOLD
import dev.mutwakil.androidide.editor.ui.hover.HoverWindow
import dev.mutwakil.androidide.eventbus.events.editor.ChangeType
import dev.mutwakil.androidide.eventbus.events.editor.ColorSchemeInvalidatedEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSelectedEvent
import dev.mutwakil.androidide.flashbar.Flashbar
import dev.mutwakil.androidide.lsp.api.ILanguageClient
import dev.mutwakil.androidide.lsp.api.ILanguageServer
import dev.mutwakil.androidide.lsp.java.utils.CancelChecker
import dev.mutwakil.androidide.lsp.models.Command
import dev.mutwakil.androidide.lsp.models.DefinitionParams
import dev.mutwakil.androidide.lsp.models.DefinitionResult
import dev.mutwakil.androidide.lsp.models.ExpandSelectionParams
import dev.mutwakil.androidide.lsp.models.Hover
import dev.mutwakil.androidide.lsp.models.HoverParams
import dev.mutwakil.androidide.lsp.models.ReferenceParams
import dev.mutwakil.androidide.lsp.models.ReferenceResult
import dev.mutwakil.androidide.lsp.models.ShowDocumentParams
import dev.mutwakil.androidide.lsp.models.SignatureHelp
import dev.mutwakil.androidide.lsp.models.SignatureHelpParams
import dev.mutwakil.androidide.models.Position
import dev.mutwakil.androidide.models.Range
import dev.mutwakil.androidide.preferences.internal.EditorPreferences
import dev.mutwakil.androidide.progress.ICancelChecker
import dev.mutwakil.androidide.syntax.colorschemes.DynamicColorScheme
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import dev.mutwakil.androidide.tasks.JobCancelChecker
import dev.mutwakil.androidide.tasks.cancelIfActive
import dev.mutwakil.androidide.tasks.doAsyncWithProgress
import dev.mutwakil.androidide.utils.DocumentUtils
import dev.mutwakil.androidide.utils.flashError
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.EditorMotionEvent
import io.github.rosemoe.sora.event.HoverEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorRenderer
import android.view.KeyEvent
import io.github.rosemoe.sora.widget.EditorSearcher
import io.github.rosemoe.sora.widget.IDEEditorSearcher
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.component.EditorBuiltinComponent
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * [CodeEditor] implementation for the IDE.
 *
 * @author Akash Yadav
 */
open class IDEEditor @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = 0,
	defStyleRes: Int = 0,
	private val editorFeatures: EditorFeatures = EditorFeatures()
) : CodeEditor(context, attrs, defStyleAttr, defStyleRes), IEditor by editorFeatures, ILspEditor {

	@Suppress("PropertyName")
	internal var _file: File? = null

	var isReadOnlyContext = false

	private var _actionsMenu: EditorActionsMenu? = null
	private var _signatureHelpWindow: SignatureHelpWindow? = null
	private var _diagnosticWindow: DiagnosticWindow? = null
	private var _hoverWindow: HoverWindow? = null
	private var documentationRequest: Job? = null

	/** Closes the documentation once the pointer is neither on the name nor on the window. */
	private var pointerLeave: Job? = null

	/** The name whose documentation the mouse opened; null when the user asked for it by other means. */
	private var pointerName: Pair<Int, Int>? = null
	private var fileVersion = AtomicInteger(0)

	/** Counts the calls of [setupLanguage], as only what the last one asked for is to be applied. */
	private val languageRequest = AtomicInteger(0)
	private val documentChangeMutex = Mutex()

	/** Hands the newest edit, and with it the whole current text, to the language servers. */
	@Volatile
	private var lastDocumentChange: Job? = null
	internal var isModified = false

	private val selectionChangeHandler = Handler(Looper.getMainLooper())
	private var selectionChangeRunner: Runnable? = Runnable {
		val languageClient = languageClient ?: return@Runnable
		val cursor = this.cursor ?: return@Runnable

		if (cursor.isSelected || _signatureHelpWindow?.isShowing == true || _hoverWindow?.isShowing == true) {
			return@Runnable
		}

		diagnosticWindow.showDiagnostic(
			languageClient.getDiagnosticAt(file, cursor.leftLine, cursor.leftColumn)
		)
	}

	/**
	 * The [CoroutineScope] for the editor.
	 *
	 * All the jobs in this scope are cancelled when the editor is released.
	 */
	val editorScope = CoroutineScope(Dispatchers.Default + CoroutineName("IDEEditor"))

	protected val eventDispatcher = EditorEventDispatcher()

	private var setupTsLanguageJob: Job? = null
	private var sigHelpCancelChecker: ICancelChecker? = null

	private var _includeDebugInfoOnCopy = false
	var includeDebugInfoOnCopy: Boolean
		get() = _includeDebugInfoOnCopy
		set(value) {
			_includeDebugInfoOnCopy = value
		}


	var languageServer: ILanguageServer? = null
		private set

	var languageClient: ILanguageClient? = null
		private set

	/**
	 * Whether the cursor position change animation is enabled for the editor.
	 */
	var isEnsurePosAnimEnabled = true

	/**
	 * The text searcher for the editor.
	 */
	lateinit var searcher: IDEEditorSearcher

	/**
	 * The signature help window for the editor.
	 */
	val signatureHelpWindow: SignatureHelpWindow
		get() {
			return _signatureHelpWindow ?: SignatureHelpWindow(this).also {
				_signatureHelpWindow = it
			}
		}

	/**
	 * The diagnostic window for the editor.
	 */
	val diagnosticWindow: DiagnosticWindow
		get() {
			return _diagnosticWindow ?: DiagnosticWindow(this).also { _diagnosticWindow = it }
		}

	val isReadyToAppend: Boolean
		get() = !isReleased && isAttachedToWindow && isLaidOut && width > 0

	companion object {

		private const val SELECTION_CHANGE_DELAY = 500L
		private const val POINTER_HOVER_DELAY = 600L
		private const val POINTER_LEAVE_DELAY = 300L
		private const val LARGE_FILE_LINE_THRESHOLD = 10000

		internal val log = LoggerFactory.getLogger(IDEEditor::class.java)

		/**
		 * Create input type flags for the editor.
		 */
		fun createInputTypeFlags(): Int {
			var flags =
				EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS
			if (EditorPreferences.visiblePasswordFlag) {
				flags = flags or EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
			}
			return flags
		}
	}

	private val lspDiagnostics = EditorDiagnostics(this)

	init {
		run {
			editorFeatures.editor = this
			eventDispatcher.editor = this
			eventDispatcher.init(editorScope)
			initEditor()
		}
	}

	/** Replaces the diagnostics the language server reported. */
	fun setDiagnostics(regions: Collection<DiagnosticRegion>) = lspDiagnostics.set(regions)

	/**
	 * Set the file for this editor.
	 */
	fun setFile(file: File?) {
		if (isReleased) {
			return
		}

		this._file = file
		file?.also {
			dispatchDocumentOpenEvent()
		}
	}

	/**
	 * Suspends the current coroutine until the editor has valid dimensions (`width > 0`).
	 *
	 * This is a **reactive** alternative to busy-waiting or `postDelayed`. It ensures that
	 * no text insertion is attempted before the editor's internal layout engine is ready,
	 * preventing the `ArrayIndexOutOfBoundsException`.
	 *
	 * @param onForceVisible A callback invoked immediately if the view is not ready.
	 * Used to set the view to `VISIBLE` and trigger the layout pass.
	 */
	suspend fun awaitLayout(onForceVisible: () -> Unit) {
		if (isReadyToAppend) return

		withContext(Dispatchers.Main) {
			onForceVisible()
		}

		return suspendCancellableCoroutine { continuation ->
			val listener = object : OnLayoutChangeListener {
				override fun onLayoutChange(
					v: View?, left: Int, top: Int, right: Int, bottom: Int,
					oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
				) {
					if ((v?.width ?: 0) > 0) {
						v?.removeOnLayoutChangeListener(this)
						if (continuation.isActive) {
							continuation.resume(Unit)
						}
					}
				}
			}

			addOnLayoutChangeListener(listener)

			continuation.invokeOnCancellation {
				removeOnLayoutChangeListener(listener)
			}
		}
	}


	/**
	 * Appends a block of text to the editor safely.
	 *
	 * It performs a final check on [isReadyToAppend] and wraps the underlying append operation
	 * in [runCatching]. This prevents the app from crashing if the editor's internal layout
	 * calculation fails during the insertion.
	 */
	@UiThread
	fun appendBatch(text: String): Boolean {
	if (!isReadyToAppend) {
		log.warn(
			"appendBatch rejected: released={}, attached={}, laidOut={}, width={}",
			isReleased,
			isAttachedToWindow,
			isLaidOut,
			width
		)
		return false
	}

	return try {
		append(text)
		true
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		log.warn("Failed to append batch to editor", e)
		false
	}
	}

	override fun setLanguageServer(server: ILanguageServer?) {
		if (isReleased) {
			return
		}
		this.languageServer = server
		server?.also {
			this.languageClient = it.client
			snippetController.apply {
				fileVariableResolver = FileVariableResolver(this@IDEEditor)
				workspaceVariableResolver = WorkspaceVariableResolver()
			}
		}
	}

	override fun setLanguageClient(client: ILanguageClient?) {
		if (isReleased) {
			return
		}
		this.languageClient = client
	}

	override fun executeCommand(command: Command?) {
		if (isReleased) {
			return
		}
		if (command == null) {
			log.warn("Cannot execute command in editor. Command is null.")
			return
		}

		log.info(String.format("Executing command '%s' for completion item.", command.title))
		when (command.command) {
			Command.TRIGGER_COMPLETION -> {
				val completion = getComponent(EditorAutoCompletion::class.java)
				completion.requireCompletion()
			}

			Command.TRIGGER_PARAMETER_HINTS -> signatureHelp()
			Command.FORMAT_CODE -> formatCodeAsync()
		}
	}

	override fun signatureHelp() {
		if (isReleased) {
			return
		}
		val languageServer = this.languageServer ?: return
		val file = this.file ?: return

		this.languageClient ?: return

		sigHelpCancelChecker?.also { it.cancel() }

		val cancelChecker = JobCancelChecker().also {
			this.sigHelpCancelChecker = it
		}

		editorScope.launch(Dispatchers.Default) {
			cancelChecker.job = coroutineContext[Job]

			val help = safeGet("signature help request") {
				val params = SignatureHelpParams(file.toPath(), cursorLSPPosition, cancelChecker)
				languageServer.signatureHelp(params)
			}

			withContext(Dispatchers.Main) {
				showSignatureHelp(help)
			}
		}.logError("signature help request")
	}

	override fun showSignatureHelp(help: SignatureHelp?) {
		if (isReleased) {
			return
		}
		signatureHelpWindow.setupAndDisplay(help)
	}

	override fun findDefinition() {
		if (isReleased) {
			return
		}
		val languageServer = this.languageServer ?: return
		val file = file ?: return

		launchCancellableAsyncWithProgress(string.msg_finding_definition) { _, cancelChecker ->
			val result = safeGet("definition request") {
				val params = DefinitionParams(file.toPath(), cursorLSPPosition, cancelChecker)
				languageServer.findDefinition(params)
			}

			onFindDefinitionResult(result)
		}?.logError("definition request")
	}

	override fun quickDocumentation() {
		// The start of a selection is inside the selected name; its end can be past it.
		requestDocumentation(cursorLSPRange.start, name = null)
	}

	/**
	 * Fetches the documentation of the name at [position] in the background, while a small window says so.
	 * Closing that window cancels the request. [name] is the one a mouse rests on, null if the user asked.
	 */
	private fun requestDocumentation(
		position: Position,
		name: Pair<Int, Int>?,
	) {
		documentationRequest?.cancel()
		val languageServer = this.languageServer?.takeIf { it.supportsHover } ?: return
		val file = file ?: return
		if (isReleased) return
		val textVersion = text.documentVersion

		documentationRequest =
			editorScope.launch {
				if (name != null) delay(POINTER_HOVER_DELAY)
				val request = coroutineContext[Job]
				val window =
					withContext(Dispatchers.Main) {
						// What the user opened is not covered by a window that merely follows the pointer.
						if (isReleased || isOutdated(file, textVersion) || (name != null && isShowingPopupWindow)) return@withContext null
						ensureWindowsDismissed()
						// A window beside a caret that is scrolled away would have no place.
						if (name == null) ensurePositionVisible(position.line, position.column, true)
						pointerName = name
						val window = _hoverWindow ?: newHoverWindow()
						window.showMessage(string.msg_loading_documentation, position)
						window.onDismiss = { request?.cancel() }
						window
					} ?: return@launch
				val hover = requestHover(languageServer, HoverParams(file.toPath(), position, JobCancelChecker(request)))
				withContext(Dispatchers.Main) {
					if (isReleased || !window.isShowing) return@withContext
					window.onDismiss = null
					if (isOutdated(file, textVersion)) {
						window.dismiss()
						return@withContext
					}
					if (hover == null) window.showMessage(string.msg_no_documentation, position) else window.show(hover, position)
				}
			}.logError("hover request")
	}

	private fun newHoverWindow(): HoverWindow =
		HoverWindow(this).also {
			it.onPointerLeave = ::leavePointer
			_hoverWindow = it
		}

	/** Leaving the name can mean entering the window, to scroll it, and the other way round. */
	private fun leavePointer() {
		if (pointerName == null) return
		pointerLeave?.cancel()
		pointerLeave =
			editorScope.launch(Dispatchers.Main) {
				delay(POINTER_LEAVE_DELAY)
				if (pointerName != null && _hoverWindow?.isPointerInside == false) dismissDocumentation()
			}
	}

	private suspend fun requestHover(
		languageServer: ILanguageServer,
		params: HoverParams,
	): Hover? =
		safeGet("hover request") {
			// Else the server could answer for the text before the last edit, whose positions differ.
			lastDocumentChange?.join()
			eventDispatcher.awaitDispatched()
			languageServer.hover(params)
		}

	private fun isOutdated(
		file: File,
		textVersion: Long,
	): Boolean = this.file != file || text.documentVersion != textVersion

	internal val isShowingDocumentation: Boolean
		get() = _hoverWindow?.isShowing == true

	/** Closes the documentation, and tells whether there was any to close. */
	fun dismissDocumentation(): Boolean {
		if (!isShowingDocumentation) return false
		_hoverWindow?.dismiss()
		return true
	}

	/** Shows the documentation of the name a mouse rests on, until it moves to another place. */
	private fun onPointerHover(event: HoverEvent) {
		pointerLeave?.cancel()
		if (isShowingDocumentation) {
			if (pointerName == null) return
			if (event.causingEvent.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
				leavePointer()
				return
			}
			if (pointerName == nameAt(event)) return
			_hoverWindow?.dismiss()
		}
		documentationRequest?.cancel()
		if (event.causingEvent.actionMasked == MotionEvent.ACTION_HOVER_EXIT) return
		val name = nameAt(event) ?: return
		requestDocumentation(Position(event.line, event.column, event.index), name)
	}

	/** The line and the start column of the name under the pointer. */
	private fun nameAt(event: HoverEvent): Pair<Int, Int>? {
		if (event.motionRegion != EditorMotionEvent.REGION_TEXT) return null
		return nameStartAt(event.line, event.column)?.let { event.line to it }
	}

	private fun nameStartAt(
		line: Int,
		column: Int,
	): Int? {
		val text = text.getLine(line)
		if (column >= text.length || !Character.isJavaIdentifierPart(text[column])) return null
		var start = column
		while (start > 0 && Character.isJavaIdentifierPart(text[start - 1])) start--
		return start
	}

	override fun findReferences() {
		if (isReleased) {
			return
		}
		val languageServer = this.languageServer ?: return
		val file = file ?: return

		launchCancellableAsyncWithProgress(string.msg_finding_references) { _, cancelChecker ->
			val result = safeGet("references request") {
				val params = ReferenceParams(file.toPath(), cursorLSPPosition, true, cancelChecker)
				languageServer.findReferences(params)
			}

			onFindReferencesResult(result)
		}?.logError("references request")
	}

	override fun expandSelection() {
		if (isReleased) {
			return
		}
		val languageServer = this.languageServer ?: return
		val file = file ?: return

		launchCancellableAsyncWithProgress(string.please_wait) { _, _ ->
			val textVersion = text.documentVersion
			val initialRange = cursorLSPRange
			// Else the server could answer for the text before the last edit, whose positions differ.
			lastDocumentChange?.join()
			eventDispatcher.awaitDispatched()
			val result = safeGet("expand selection request") {
				val params = ExpandSelectionParams(file.toPath(), initialRange)
				languageServer.expandSelection(params)
			} ?: initialRange

			withContext(Dispatchers.Main) {
				// The result has the positions of the text it was asked for.
				if (!isReleased && text.documentVersion == textVersion) {
					setSelection(result)
				}
			}
		}?.logError("expand selection request")
	}

	/** Whether the diagnostic, signature help, actions menu or completion popup is showing. */
	val isShowingPopupWindow: Boolean
		get() =
			_diagnosticWindow?.isShowing == true ||
				_hoverWindow?.isShowing == true ||
				_signatureHelpWindow?.isShowing == true ||
				_actionsMenu?.isShowing == true ||
				getComponent(EditorAutoCompletion::class.java).isShowing

	override fun ensureWindowsDismissed() {
		if (_diagnosticWindow?.isShowing == true) {
			_diagnosticWindow?.dismiss()
		}

		if (_signatureHelpWindow?.isShowing == true) {
			_signatureHelpWindow?.dismiss()
		}

		if (_hoverWindow?.isShowing == true) {
			_hoverWindow?.dismiss()
		}

		if (_actionsMenu?.isShowing == true) {
			_actionsMenu?.dismiss()
		}
		// Dismiss autocomplete window if showing
		val completion = getComponent(EditorAutoCompletion::class.java)
		if (completion.isShowing) {
			completion.hide()
		}
	}

	fun dismissPopupWindows() {
		if (_diagnosticWindow?.isShowing == true) {
			_diagnosticWindow?.dismiss()
		}

		if (_signatureHelpWindow?.isShowing == true) {
			_signatureHelpWindow?.dismiss()
		}

		if (_hoverWindow?.isShowing == true) {
			_hoverWindow?.dismiss()
		}

		if (_actionsMenu?.isShowing == true) {
			_actionsMenu?.dismiss()
		}
	}

	// not overridable!
	final override fun <T : EditorBuiltinComponent?> replaceComponent(
		clazz: Class<T>,
		replacement: T & Any
	) {
		super.replaceComponent(clazz, replacement)
	}

	// not overridable
	final override fun <T : EditorBuiltinComponent?> getComponent(clazz: Class<T>): T & Any {
		return super.getComponent(clazz)
	}

	/** [GhostTextRenderer] extends [TracingEditorRenderer], so this keeps the block-line
	 * data-race guards while also drawing inline ghost text. */
	override fun onCreateRenderer(): EditorRenderer = GhostTextRenderer(this)

	/** The marks on lines, by the number of the line. They do not move with the text. */
	var lineMarks: Map<Int, LineMark>
		get() = ghostRenderer?.lineMarks.orEmpty()
		set(value) {
			val renderer = ghostRenderer ?: return
			val hadIcons = renderer.hasSideHintIcons()
			renderer.lineMarks = value
			// Icons take room from the text, which can be wrapped
			if (renderer.hasSideHintIcons() != hadIcons && isWordwrap) rebuildLayout()
			invalidate()
		}

	private val ghostRenderer: GhostTextRenderer?
		get() = renderer as? GhostTextRenderer

	/**
	 * Shows [text] as dimmed inline ghost text at the current cursor position, owned by
	 * [pluginId], so that another plugin cannot dismiss it.
	 */
	fun showInlineSuggestion(pluginId: String, text: String) {
		if (isReleased || text.isEmpty()) return
		val renderer = ghostRenderer ?: return
		renderer.setSuggestion(text, cursor.leftLine, cursor.leftColumn, pluginId)
		invalidate()
	}

	/** Removes the showing ghost text only if it is owned by [pluginId]. */
	fun dismissInlineSuggestion(pluginId: String) {
		if (ghostRenderer?.clearSuggestionFor(pluginId) == true) {
			invalidate()
		}
	}

	/** Removes any ghost text: an edit or a cursor move makes its anchor meaningless. */
	fun dismissInlineSuggestion() {
		val renderer = ghostRenderer ?: return
		if (renderer.hasSuggestion) {
			renderer.clearSuggestion()
			invalidate()
		}
	}

	/** Commits the showing ghost text at the cursor. Returns false if there was none. */
	fun acceptInlineSuggestion(): Boolean {
		if (isReleased) return false
		val renderer = ghostRenderer ?: return false
		val suggestion = renderer.takeSuggestion() ?: return false
		commitText(suggestion)
		invalidate()
		return true
	}

	/** The Tab action for the symbol bar: ghost text first, like the hardware Tab key. */
	fun dispatchTab() {
		if (isReleased || acceptInlineSuggestion()) return
		if (snippetController.isInSnippet()) {
			snippetController.shiftToNextTabStop()
			return
		}
		indentOrCommitTab()
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
		if (keyCode == KeyEvent.KEYCODE_TAB && event.hasNoModifiers() && acceptInlineSuggestion()) {
			return true
		}
		return super.onKeyDown(keyCode, event)
	}

	private var layoutRebuildPending = false

	/** Rebuilds the text layout on the next main-loop turn, coalescing repeat requests from
	* consecutive skipped frames. See [TracingEditorRenderer.draw]. */
	internal fun rebuildLayout() {
		if (layoutRebuildPending) return
		layoutRebuildPending = true
		post {
			layoutRebuildPending = false
			if (isReleased) return@post
			createLayout()
			invalidate()
		}
	}

	override fun release() {
		ensureWindowsDismissed()

		if (isReleased) {
			return
		}

		super.release()

		snippetController.apply {
			(fileVariableResolver as? AbstractSnippetVariableResolver?)?.close()
			(workspaceVariableResolver as? AbstractSnippetVariableResolver?)?.close()

			fileVariableResolver = null
			workspaceVariableResolver = null
		}

		_actionsMenu?.destroy()

		_actionsMenu = null
		_signatureHelpWindow = null
		_diagnosticWindow = null
		_hoverWindow = null

		languageServer = null
		languageClient = null

		_file = null
		fileVersion.set(0)
		markUnmodified()

		editorFeatures.editor = null
		eventDispatcher.editor = null

		eventDispatcher.destroy()

		selectionChangeRunner?.also { selectionChangeHandler.removeCallbacks(it) }
		selectionChangeRunner = null

		if (EventBus.getDefault().isRegistered(this)) {
			EventBus.getDefault().unregister(this)
		}

		setupTsLanguageJob?.cancel("Editor is releasing resources.")

		if (editorScope.isActive) {
			editorScope.cancelIfActive("Editor is releasing resources.")
		}
	}

	override fun getSearcher(): EditorSearcher {
		return this.searcher
	}

	/**
	 * Disables IME text extraction for large files (exceeding [LARGE_FILE_LINE_THRESHOLD] lines) to prevent massive
	 * IPC (Binder) payloads, fixing "oneway spamming" errors and UI lag during typing.
	 */
	override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
		val connection = super.onCreateInputConnection(outAttrs)

		if (this.lineCount > LARGE_FILE_LINE_THRESHOLD) {
			outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
		}

		return connection
	}

	override fun getExtraArguments(): Bundle {
		return super.getExtraArguments().apply {
			putString(IEditor.KEY_FILE, file?.absolutePath)
		}
	}

	override fun ensurePositionVisible(line: Int, column: Int, noAnimation: Boolean) {
		super.ensurePositionVisible(line, column, !isEnsurePosAnimEnabled || noAnimation)
	}

	override fun getTabWidth(): Int {
		return EditorPreferences.tabSize
	}

	override fun beginSearchMode() {
		throw UnsupportedOperationException(
			"Search ActionMode is not supported. Use CodeEditorView.beginSearch() instead."
		)
	}

	override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
		super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
		if (!gainFocus) {
			ensureWindowsDismissed()
		}
	}

	/**
	 * Analyze the opened file and publish the diagnostics result.
	 */
	open fun analyze() {
		if (isReleased) {
			return
		}
		if (editorLanguage !is IDELanguage) {
			return
		}

		val languageServer = languageServer ?: return
		val file = file ?: return

		editorScope.launch {
			val result = safeGet("LSP file analysis") { languageServer.analyze(file.toPath()) }
			languageClient?.publishDiagnostics(result)
		}.logError("LSP file analysis")
	}

	/**
	 * Mark this editor as NOT modified.
	 */
	open fun markUnmodified() {
		this.isModified = false
	}

	/**
	 * Mark this editor as modified.
	 */
	open fun markModified() {
		this.isModified = true
	}

	/**
	 * Notify the language server that the file in this editor is about to be closed.
	 */
	open fun notifyClose() {
		if (isReleased) {
			return
		}
		file ?: run {
			log.info("Cannot notify language server. File is null.")
			return
		}

		dispatchDocumentCloseEvent()

		_actionsMenu?.unsubscribeEvents()
		selectionChangeRunner?.also {
			selectionChangeHandler.removeCallbacks(it)
		}

		selectionChangeRunner = null

		ensureWindowsDismissed()
	}

	/**
	 * Called when this editor is selected and visible to the user.
	 */
	open fun onEditorSelected() {
		if (isReleased) {
			return
		}

		file ?: return
		dispatchDocumentSelectedEvent()
	}

	/**
	 * Dispatches the [DocumentSaveEvent] for this editor.
	 */
	open fun dispatchDocumentSaveEvent() {
		markUnmodified()
		if (isReleased) {
			return
		}
		if (file == null) {
			return
		}
		eventDispatcher.dispatch(DocumentSaveEvent(file!!.toPath()))
	}

	/**
	 * Called when the color scheme has been invalidated. This usually happens when the user reloads
	 * the color schemes.
	 */
	@Suppress("unused")
	@Subscribe(threadMode = ThreadMode.MAIN_ORDERED)
	open fun onColorSchemeInvalidated(event: ColorSchemeInvalidatedEvent?) {
		val file = file ?: return
		setupLanguage(file)
	}

	/**
	 * Setup the editor language for the given [file].
	 *
	 * This applies a proper [Language] and the color scheme to the editor.
	 */
	open fun setupLanguage(file: File?) {
		if (isReleased) {
			return
		}
		if (file == null) {
			return
		}

		val request = languageRequest.incrementAndGet()
		createLanguage(file) { language ->
			val extension = file.extension
			if (language is TreeSitterLanguage) {
				// If the editor is released before the scheme is read, nothing below runs
				val onReleased = editorScope.coroutineContext.job.invokeOnCompletion { language.destroy() }
				IDEColorSchemeProvider.readSchemeAsync(
					context = context, coroutineScope = editorScope,
					type = extension
				) { scheme ->
					onReleased.dispose()
					if (request == languageRequest.get()) {
						applyTreeSitterLang(language, extension, scheme)
					} else {
						language.destroy()
					}
				}
			} else {
				setEditorLanguage(language)
				// The background and the like come from the scheme for every file
				IDEColorSchemeProvider.readSchemeAsync(context = context, coroutineScope = editorScope) { scheme ->
					if (!isReleased && scheme != null && request == languageRequest.get()) {
						applyScheme(scheme)
					}
				}
			}
		}
	}

	private fun applyScheme(scheme: SchemeAndroidIDE) {
		if (scheme is DynamicColorScheme) {
			scheme.apply(context)
		}
		colorScheme = scheme
	}

	/**
	 * Applies the given [TreeSitterLanguage] and the [color scheme][scheme] for the given [file type][type].
	 */
	open fun applyTreeSitterLang(
		language: TreeSitterLanguage, type: String,
		scheme: SchemeAndroidIDE?
	) {
		applyTreeSitterLangInternal(language, type, scheme)
	}

	private fun applyTreeSitterLangInternal(
		language: TreeSitterLanguage, type: String,
		scheme: SchemeAndroidIDE?
	) {
		if (isReleased) {
			language.destroy()
			return
		}
		var finalScheme = if (scheme != null) {
			scheme
		} else {
			log.error("Failed to read current color scheme")
			SchemeAndroidIDE.newInstance(context)
		}

		if (finalScheme is IDEColorScheme) {

			language.setupWith(finalScheme)

			if (finalScheme.getLanguageScheme(type) == null) {
				log.warn("Color scheme does not support file type '{}'", type)
				finalScheme = SchemeAndroidIDE.newInstance(context)
			}
		}

		applyScheme(finalScheme)
		setEditorLanguage(language)
	}

	private inline fun createLanguage(file: File, crossinline callback: (Language?) -> Unit) {

		// 1 -> If the given File object does not represent a file, return emtpy language
		if (!file.isFile) {
			return callback(EmptyLanguage())
		}

		// 2 -> In case a TreeSitterLanguage has been registered for this file type,
		//      Initialize the TreeSitterLanguage asynchronously and then invoke the callback
		if (TreeSitterLanguageProvider.hasTsLanguage(file)) {

			// lazily create TS languages as they need to read files from assets
			setupTsLanguageJob = editorScope.launch {
				callback(TreeSitterLanguageProvider.forFile(file, context))
			}.also { job ->
				job.invokeOnCompletion { err ->
					if (err != null) {
						log.error("Failed to setup tree sitter language for file: {}", file, err)
					}

					setupTsLanguageJob = null
				}
			}

			return
		}

		// 3 -> Check if we have ANTLR4 lexer-based languages for this file,
		//      return the language if we do, otherwise return an empty language
		val lang = when (FileUtils.getFileExtension(file)) {
			"gradle" -> GroovyLanguage()
			"c", "h", "cc", "cpp", "cxx" -> CppLanguage()
			else -> EmptyLanguage()
		}

		callback(lang)
	}

	/**
	 * Initialize the editor.
	 */
	protected open fun initEditor() {

		lineNumberMarginLeft = SizeUtils.dp2px(2f).toFloat()

		_actionsMenu = EditorActionsMenu(this).also {
			it.init()
		}

		markUnmodified()

		searcher = IDEEditorSearcher(this)
		colorScheme = SchemeAndroidIDE.newInstance(context)
		inputType = createInputTypeFlags()

		// Off, because sora-editor also takes phones and emulators that report a wrong keyboard
		// configuration for having a hardware keyboard. The system hides the soft keyboard itself
		// when a real one is connected, as the user set it.
		isDisableSoftKbdIfHardKbdAvailable = false

		val window = EditorCompletionWindow(this)
		window.setAdapter(CompletionListAdapter())
		replaceComponent(EditorAutoCompletion::class.java, window)

		getComponent(EditorTextActionWindow::class.java).isEnabled = false

		subscribeEvent(ContentChangeEvent::class.java) { event, _ ->
			if (isReleased) {
				return@subscribeEvent
			}

			dismissInlineSuggestion()
			markModified()
			file ?: return@subscribeEvent

			val change =
				editorScope.launch {
					documentChangeMutex.withLock { dispatchDocumentChangeEvent(event) }
				}
			lastDocumentChange = change
			editorScope.launch {
				change.join()
				checkForSignatureHelp(event)
			}
		}

		subscribeEvent(HoverEvent::class.java) { event, _ -> if (!isReleased) onPointerHover(event) }

		subscribeEvent(SelectionChangeEvent::class.java) { _, _ ->
			if (isReleased) {
				return@subscribeEvent
			}

			dismissInlineSuggestion()

			if (_diagnosticWindow?.isShowing == true) {
				_diagnosticWindow?.dismiss()
			}

			selectionChangeRunner?.also {
				selectionChangeHandler.removeCallbacks(it)
				selectionChangeHandler.postDelayed(it, SELECTION_CHANGE_DELAY)
			}
		}

		EventBus.getDefault().register(this)
	}

	private inline fun launchCancellableAsyncWithProgress(
		@StringRes message: Int,
		crossinline action: suspend CoroutineScope.(flashbar: Flashbar, cancelChecker: ICancelChecker) -> Unit
	): Job? {
		if (isReleased) {
			return null
		}

		return editorScope.launch {
				doAsyncWithProgress(
					action = action,
					configureFlashbar = { builder, cancelChecker ->
						configureFlashbar(builder, message, cancelChecker)
					},
				)
			}
	}

	protected open suspend fun onFindDefinitionResult(
		result: DefinitionResult?,
	) = withContext(Dispatchers.Main) {

		if (isReleased) {
			return@withContext
		}

		val languageClient = languageClient ?: run {
			log.error("No language client found to handle the definitions result")
			return@withContext
		}

		if (result == null) {
			log.error("Invalid definitions result from language server (null)")
			flashError(string.msg_no_definition)
			return@withContext
		}

		val locations = result.locations
		if (locations.isEmpty()) {
			log.error("No definitions found")
			flashError(string.msg_no_definition)
			return@withContext
		}

		if (locations.size != 1) {
			languageClient.showLocations(locations)
			return@withContext
		}

		val (file1, range) = locations[0]
		if (DocumentUtils.isSameFile(file1, file!!.toPath())) {
			setSelection(range)
			return@withContext
		}

		languageClient.showDocument(ShowDocumentParams(file1, range))
	}

	protected open suspend fun onFindReferencesResult(result: ReferenceResult?) =
		withContext(Dispatchers.Main) {

			if (isReleased) {
				return@withContext
			}

			val languageClient = languageClient ?: run {
				log.error("No language client found to handle the references result")
				return@withContext
			}

			if (result == null) {
				log.error("Invalid references result from language server (null)")
				flashError(string.msg_no_references)
				return@withContext
			}

			val locations = result.locations
			if (locations.isEmpty()) {
				log.error("No references found")
				flashError(string.msg_no_references)
				return@withContext
			}

			if (result.locations.size == 1) {
				val (file, range) = result.locations[0]

				if (DocumentUtils.isSameFile(file, getFile()!!.toPath())) {
					setSelection(range)
					return@withContext
				}
			}

			languageClient.showLocations(result.locations)
		}

	protected open fun dispatchDocumentOpenEvent() {
		if (isReleased) {
			return
		}

		val file = this.file ?: return

		this.fileVersion.set(0)

		val openEvent = DocumentOpenEvent(file.toPath(), text.toString(), fileVersion.get())

		eventDispatcher.dispatch(openEvent)
	}

	protected open fun dispatchDocumentChangeEvent(event: ContentChangeEvent) {
		if (isReleased) {
			return
		}

		val file = file?.toPath() ?: return
		var type = ChangeType.INSERT
		if (event.action == ContentChangeEvent.ACTION_DELETE) {
			type = ChangeType.DELETE
		} else if (event.action == ContentChangeEvent.ACTION_SET_NEW_TEXT) {
			type = ChangeType.NEW_TEXT
		}
		var changeDelta = if (type == ChangeType.NEW_TEXT) 0 else event.changedText.length
		if (type == ChangeType.DELETE) {
			changeDelta = -changeDelta
		}
		val start = event.changeStart
		val end = event.changeEnd
		val changeRange = Range(
			Position(start.line, start.column, start.index),
			Position(end.line, end.column, end.index)
		)
		val changedText = event.changedText.toString()
		val changeEvent = DocumentChangeEvent(
			file, changedText, text.toString(), fileVersion.incrementAndGet(), type,
			changeDelta, changeRange
		)

		eventDispatcher.dispatch(changeEvent)
	}

	protected open fun dispatchDocumentSelectedEvent() {
		if (isReleased) {
			return
		}
		val file = file ?: return
		eventDispatcher.dispatch(DocumentSelectedEvent(file.toPath()))
	}

	protected open fun dispatchDocumentCloseEvent() {
		if (isReleased) {
			return
		}
		val file = file ?: return

		eventDispatcher.dispatch(DocumentCloseEvent(file.toPath(), cursorLSPRange))
	}

	/**
	 * Checks if the content change event should trigger signature help. Signature help trigger
	 * characters are :
	 *
	 *
	 *  * `'('` (parentheses)
	 *  * `','` (comma)
	 *
	 *
	 * @param event The content change event.
	 */
	private fun checkForSignatureHelp(event: ContentChangeEvent) {
		if (isReleased) {
			return
		}
		if (languageServer == null) {
			return
		}
		val changeLength = event.changedText.length
		if (event.action != ContentChangeEvent.ACTION_INSERT || changeLength < 1 || changeLength > 2) {
			// change length will be 1 if ',' is inserted
			// changeLength will be 2 as '(' and ')' are inserted at the same time
			return
		}

		val ch = event.changedText[0]
		if (ch == '(' || ch == ',') {
			signatureHelp()
		}
	}

	private fun configureFlashbar(
		builder: Flashbar.Builder, @StringRes message: Int,
		cancelChecker: ICancelChecker
	) {
		builder.message(message).primaryActionText(android.R.string.cancel)
			.primaryActionTapListener { bar: Flashbar ->
				cancelChecker.cancel()
				bar.dismiss()
			}
	}

	private inline fun <T> safeGet(name: String, action: () -> T): T? {
		return try {
			action()
		} catch (err: Throwable) {
			logError(err, name)
			null
		}
	}

	private fun Job.logError(action: String): Job = apply {
		invokeOnCompletion { err -> logError(err, action) }
	}

	private fun logError(err: Throwable?, action: String) {
		err ?: return
		if (CancelChecker.isCancelled(err)) {
			log.warn("{} has been cancelled", action)
		} else {
			log.error("{} failed", action)
		}
	}

	override fun setSelectionAround(line: Int, column: Int) {
		editorFeatures.setSelectionAround(line, column)
	}

	fun setSelectionFromPoint(x: Float, y: Float) {
		if (isReleased) return

		try {
			val packedPos = getPointPosition(x, y)

			val line = (packedPos ushr 32).toInt()
			val column = (packedPos and 0xffffffffL).toInt()
			if (line < 0 || column < 0) return

			setSelection(line, column)
		} catch (e: Exception) {
			log.error("Error setting selection from point", e)
		}
	}

	fun selectWordOrOperatorAtCursor() {
		if (isReleased) return
		selectCurrentWord()
		if (cursor.isSelected) return
		val line = cursor.leftLine
		val column = cursor.leftColumn
		val columnCount = text.getColumnCount(line)
		if (column < 0 || column >= columnCount) return
		val range = text.getOperatorRangeAt(line, column) ?: return
		val (startCol, endCol) = range
		setSelectionRegion(line, startCol, line, endCol)
	}
}
