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

package io.github.rosemoe.sora.editor.ts

import android.os.Handler
import android.os.Looper
import dev.mutwakil.androidide.syntax.colorschemes.SchemeAndroidIDE
import com.itsaky.androidide.treesitter.TSInputEdit
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.treesitter.string.UTF16String
import dev.mutwakil.androidide.treesitter.api.TreeSitterInputEdit
import dev.mutwakil.androidide.treesitter.api.TreeSitterQueryCapture
import dev.mutwakil.androidide.treesitter.api.safeExecQueryCursor
import io.github.rosemoe.sora.editor.ts.predicate.builtin.MatchResults
import io.github.rosemoe.sora.editor.ts.spans.TsSpanFactory
import io.github.rosemoe.sora.lang.analysis.StyleReceiver
import io.github.rosemoe.sora.lang.styling.CodeBlock
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.line.LineBackground
import io.github.rosemoe.sora.lang.styling.line.LineGutterBackground
import io.github.rosemoe.sora.text.ContentReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * @author Akash Yadav
 */
class TsAnalyzeWorker(
  private val analyzer: TsAnalyzeManager,
  private val languageSpec: TsLanguageSpec,
  private val theme: TsTheme,
  private val styles: Styles,
  private val reference: ContentReference,
  private val spanFactory: TsSpanFactory,
) {
  companion object {
    private val log = LoggerFactory.getLogger(TsAnalyzeWorker::class.java)
  }

  var stylesReceiver: StyleReceiver? = null

  @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
  private val analyzerContext = newSingleThreadContext("TsAnalyzeWorkerContext")

  private val analyzerScope = CoroutineScope(analyzerContext)
  private val messageChannel = LinkedBlockingQueue<Message<*>>()
  private var analyzerJob: Job? = null

  private var isInitialized = false

  @Volatile
  private var isDestroyed = false
  private val isReleased = AtomicBoolean()

  /** The parser and the queries can be in the middle of their work when the editor closes the spec. */
  private val hasSpec = languageSpec.acquire()

  val document = TsTextDocument(languageSpec.language)

  internal val tree: TSTree?
    get() = document.tree

  internal val text: UTF16String
    get() = document.text

  internal fun init(init: Init) {
    if (isDestroyed) {
      log.warn("Received Init after TsAnalyzeWorker has been destroyed. Ignoring...")
      return
    }

    messageChannel.offer(init)
  }

  /** Takes an edit, whose lines the spans were told before. */
  internal fun onEdit(mod: Mod) = synchronized(this) {
    // [updateStyles] looks for edits and replaces the spans under this lock too. So either it finds this
    // edit, or the spans that it made for the text before are marked here.
    (styles.spans as? LineSpansGenerator)?.apply {
      lineCount = reference.lineCount
      markStale()
    }
    lineSpansCache.finishEdit()
    onMod(mod)
  }

  private fun onMod(mod: Mod) {
    if (isDestroyed) {
      log.warn("Received Mod after TsAnalyzeWorker has been destroyed. Ignoring...")
      return
    }

    messageChannel.offer(mod)
  }

  fun stop() {
    log.debug("Stopping TsAnalyzeWorker...")
    document.requestCancellation()
    synchronized(this) {
      isDestroyed = true
    }
    messageChannel.clear()

    if (analyzerJob == null) {
      releaseResources()
    } else {
      messageChannel.offer(Stop)
    }
  }

  fun start() {
    check(!isDestroyed) { "TsAnalyeWorker has already been destroyed" }

    analyzerJob =
      analyzerScope
        .launch {
          try {
            while (!isDestroyed && isActive) {
              processNextMessage()
            }
          } finally {
            releaseResources()
          }
        }.also { job ->
          job.invokeOnCompletion { error ->
            if (error != null && error !is CancellationException) {
              log.error("Analyzer job failed", error)
            } else {
              log.info("Analyzer job completed")
            }
          }
        }
  }

  private fun releaseResources() {
    if (!isReleased.compareAndSet(false, true)) return
    try {
      document.close()
    } finally {
      if (hasSpec) languageSpec.release()
      analyzerContext.close()
    }
  }

  fun addBreakpoint(line: Int) = toggleBreakpoint(line = line, addOnly = true)

  fun removeBreakpoint(line: Int) = toggleBreakpoint(line = line, removeOnly = true)

  fun removeAllBreakpoints() {
    styles.lineStyles?.forEach { style ->
      style.eraseStyle(LineGutterBackground::class.java)
    }
    refreshLineStyles()
  }

  fun toggleBreakpoint(
    line: Int,
    addOnly: Boolean = false,
    removeOnly: Boolean = false,
  ) {
    require(!(addOnly && removeOnly)) {
      "set either addOnly or removeOnly, not both"
    }

    val lineStyle = styles.lineStyles?.firstOrNull { it.line == line }
    val gutterBg = lineStyle?.findOne(LineGutterBackground::class.java)
    var notify = true

    if (gutterBg == null && !removeOnly) {
      styles.addLineStyle(
        LineGutterBackground(line) { scheme ->
          scheme.getColor(SchemeAndroidIDE.BREAKPOINT_LINE_INDICATOR)
        },
      )
    } else if (!addOnly) {
      styles.eraseLineStyle(line, LineGutterBackground::class.java)
    } else {
      notify = false
    }

    if (notify) {
      refreshLineStyles()
    }
  }

  fun highlightLine(line: Int) {
    val lineStyle = styles.lineStyles?.firstOrNull { it.line == line }
    val lineBg = lineStyle?.findOne(LineBackground::class.java)
    if (lineBg == null) {
      styles.addLineStyle(
        LineBackground(line) { scheme ->
          scheme.getColor(SchemeAndroidIDE.BREAKPOINT_LINE_BG)
        },
      )
      refreshLineStyles()
    }
  }

  fun unhighlightLines() {
    styles.lineStyles?.forEach { style ->
      style.eraseStyle(LineBackground::class.java)
    }
    refreshLineStyles()
  }

  private fun refreshLineStyles() {
    // We can call styles.finishBuilding() instead of sorting lineStyles manually
    // but finishBuilding() performs some unnecessary tasks like iterating over and sorting
    // blockLines as well, which we don't need to do here
    // As a result, we manually sort the line styles to avoid that unnecessary processing
    styles.lineStyles?.sort()
    stylesReceiver?.setStyles(analyzer, styles)
  }

  private fun processNextMessage() {
    val message = messageChannel.take()
    if (isDestroyed) {
      return
    }

    try {
      when (message) {
        is Init -> {
          doInit(message)
          languageSpec.prepareLocals()
        }
        is Mod -> doMod(message)
      }
    } catch (err: Throwable) {
      val langName = languageSpec.language.name
      val msgType = message.javaClass.simpleName
      val msgTypeSuffix =
        if (message is Mod) {
          "[start=${message.data.start}, end=${message.data.end}, type=${if (message.data.changedText == null) "delete" else "insert"}]"
        } else {
          ""
        }
      val pendingMsgs = messageChannel.size
      log.error(
        "AnalyzeWorker[lang={}, message={}{}], pendingMsgs={}] crashed",
        langName,
        msgType,
        msgTypeSuffix,
        pendingMsgs,
        err,
      )
    }
  }

  private fun doInit(init: Init) {
    document.requestCancellationAndWaitIfParsing()

    check(!isInitialized) {
      "'Init' must be the first message to TsAnalyzeWorker"
    }

    document.doInit(init.data)
    document.reparse()
    updateStyles()

    isInitialized = true
  }

  private fun doMod(mod: Mod) {
    check(isInitialized) {
      "'Init' must be the first message to TsAnalyzeWorker"
    }

    val textMod = mod.data
    val edit = textMod.edit

    val oldTree = tree!!
    oldTree.edit(edit)

    document.doMod(textMod)

    (edit as? TreeSitterInputEdit?)?.recycle()

    document.requestCancellationAndWaitIfParsing()

    if (isDestroyed) {
      return
    }

    document.reparse(oldTree)

    oldTree.close()
    updateStyles()
  }

  /** Shared by the spans of all edits. See [LineSpansCache]. */
  private val lineSpansCache = LineSpansCache()
  private val lineSpansExecutor = LineSpansGenerator.newExecutor()
  private val matchResults = MatchResults()

  private fun updateStyles() {
    // The analyzer stopped, or there is a newer edit, whose own update replaces this one.
    val isOutdated = { isDestroyed || messageChannel.isNotEmpty() }
    if (isOutdated() || tree?.canAccess() != true) {
      return
    }

    val tree = tree!!
    val lines = TextLines(text.toString(), matchResults)
    val scopedVariables = TsScopedVariables(tree, lines, languageSpec, isOutdated)
    if (isOutdated()) {
      return
    }

    // Use separate tree copies for the background worker and the UI thread
    // to prevent concurrent access crashes.
    val newSpans =
      LineSpansGenerator(
        tree.copy(),
        reference.lineCount,
        lines,
        theme,
        languageSpec,
        scopedVariables,
        spanFactory,
        requestRedraw = { lines -> stylesReceiver?.updateStyles(analyzer, styles, lines) },
        cache = lineSpansCache,
        executor = lineSpansExecutor,
      )
    val newBrackets = TsBracketPairs(tree.copy(), languageSpec)

    synchronized(this) {
      if (isDestroyed) {
        newSpans.destroy()
        newBrackets.close()
        return
      }

      val oldBrackets = analyzer.currentBracketPairs
      (styles.spans as? LineSpansGenerator?)?.destroy()
      newSpans.show()
      // An edit that came meanwhile told only the old spans, and these are of the text before it
      if (messageChannel.isNotEmpty()) newSpans.markStale()
      styles.spans = newSpans
      analyzer.currentBracketPairs = newBrackets

      // This draws no line again whose spans did not change. The editor reads the spans of all the visible
      // lines after it though, to measure them, and that has the new ones made.
      stylesReceiver?.updateStyles(analyzer, styles, ChangedLines(lineSpansCache))
      stylesReceiver?.updateBracketProvider(analyzer, newBrackets)

      oldBrackets?.let { Handler(Looper.getMainLooper()).post { it.close() } }
    }

    // The colors do not wait for these, which can take as long as all before
    updateCodeBlocks(lines, isOutdated)
  }

  private fun updateCodeBlocks(text: CharSequence, isOutdated: () -> Boolean) {
    if (isOutdated()) return
    val newBlocks = collectCodeBlocks(text, isOutdated) ?: return

    synchronized(this) {
      if (isOutdated()) return
      styles.blocks = newBlocks
      styles.finishBuilding()
      stylesReceiver?.updateStyles(analyzer, styles, ChangedLines(lineSpansCache))
    }
  }

  private fun collectCodeBlocks(text: CharSequence, isOutdated: () -> Boolean): MutableList<CodeBlock>? {
    if (languageSpec.blocksQuery.patternCount == 0 ||
      !languageSpec.blocksQuery.canAccess() ||
      tree?.canAccess() != true
    ) {
      return null
    }

    val blocks = mutableListOf<CodeBlock>()
    TSQueryCursor.create().use { cursor ->

      cursor.safeExecQueryCursor(
        query = languageSpec.blocksQuery,
        tree = tree,
        recycleNodeAfterUse = true,
        matchCondition = { !isOutdated() },
        onClosedOrEdited = { blocks.clear() },
        debugName = "TsAnalyzeManager.updateCodeBlocks()",
      ) { match ->
        if (!languageSpec.blocksPredicator.doPredicate(
            languageSpec.predicates,
            text,
            match,
          )
        ) {
          return@safeExecQueryCursor
        }

        match.captures.forEach { capture ->
          val block = CodeBlock()
          var node = capture.node
          val start = node.startPoint

          block.startLine = start.row
          block.startColumn = start.column / 2

          val end =
            if (languageSpec.blocksQuery
                .getCaptureNameForId(capture.index)
                .endsWith(".marked")
            ) {
              // Goto last terminal element
              while (node.childCount > 0) {
                node = node.getChild(node.childCount - 1)
              }
              node.startPoint
            } else {
              node.endPoint
            }
          block.endLine = end.row
          block.endColumn = end.column / 2
          if (block.endLine - block.startLine > 1) {
            blocks.add(block)
          }

          (capture as? TreeSitterQueryCapture?)?.recycle()
        }
      }
    }

    return blocks.asSequence().distinct().toMutableList()
  }
}

internal interface Message<T> {
  val data: T
}

internal data class Init(
  override val data: TextInit,
) : Message<TextInit>

internal data class Mod(
  override val data: TextMod,
) : Message<TextMod>

internal object Stop : Message<Unit> {
  override val data = Unit
}

internal data class TextInit(
  val text: String,
  val contentVersion: Long,
)

internal data class TextMod(
  val start: Int,
  val end: Int,
  val edit: TSInputEdit,
  val changedText: String?,
  val contentVersion: Long,
)