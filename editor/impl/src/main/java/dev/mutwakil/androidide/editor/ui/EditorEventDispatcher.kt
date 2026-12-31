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

import dev.mutwakil.androidide.eventbus.events.editor.DocumentChangeEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentCloseEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentOpenEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSaveEvent
import dev.mutwakil.androidide.eventbus.events.editor.DocumentSelectedEvent
import dev.mutwakil.androidide.projects.FileManager.onDocumentClose
import dev.mutwakil.androidide.projects.FileManager.onDocumentContentChange
import dev.mutwakil.androidide.projects.FileManager.onDocumentOpen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException

/**
 * Dispatches events for the editor.
 *
 * @author Akash Yadav
 */
class EditorEventDispatcher(
  var editor: IDEEditor? = null
) {

  /** Events, and the markers of [awaitDispatched] between them. */
  private val eventQueue = Channel<Any>(Channel.UNLIMITED)
  private var eventDispatcherJob: Job? = null

  companion object {

    private val log = LoggerFactory.getLogger(EditorEventDispatcher::class.java)
  }

  fun init(scope: CoroutineScope) {
    eventDispatcherJob = scope.launch(Dispatchers.Default) {
      while (isActive) {
        dispatchNextEvent()
      }
    }.also {
      it.invokeOnCompletion { error ->
        if (error != null && error !is CancellationException) {
          log.error("Failed to dispatch editor events", error)
        }
      }
    }
  }

  fun dispatch(event: DocumentEvent) {
    check(eventQueue.trySend(event).isSuccess) {
      "Failed to dispatch event: $event"
    }
  }

  /** Returns when every event queued before this call has been delivered. Cancelled if this is destroyed first. */
  suspend fun awaitDispatched() {
    val job = eventDispatcherJob ?: return
    val marker = CompletableDeferred<Unit>(parent = job)
    eventQueue.trySend(marker)
    marker.await()
  }

  private suspend fun dispatchNextEvent() {
    // This must not block a thread. One would stay blocked after the editor is closed, and those of the
    // dispatcher are limited.
    val event = eventQueue.receive()

    if (event is CompletableDeferred<*>) {
      @Suppress("UNCHECKED_CAST")
      (event as CompletableDeferred<Unit>).complete(Unit)
      return
    }

    if (editor?.isReleased != false) {
      return
    }

    when (event) {
      is DocumentOpenEvent -> dispatchOpen(event)
      is DocumentChangeEvent -> dispatchChange(event)
      is DocumentSaveEvent -> dispatchSave(event)
      is DocumentCloseEvent -> dispatchClose(event)
      is DocumentSelectedEvent -> dispatchSelected(event)
      else -> throw IllegalArgumentException("Unknown document event: $event")
    }
  }

  private fun dispatchOpen(event: DocumentOpenEvent) {
    onDocumentOpen(event)
    post(event)
  }

  private fun dispatchChange(event: DocumentChangeEvent) {
    onDocumentContentChange(event)
    post(event)
  }

  private fun dispatchSave(event: DocumentSaveEvent) {
    post(event)
  }

  private fun dispatchClose(event: DocumentCloseEvent) {
    onDocumentClose(event)
    post(event)
  }

  private fun dispatchSelected(event: DocumentSelectedEvent) {
    post(event)
  }

  private fun post(event: DocumentEvent) {
    EventBus.getDefault().post(event)
  }

  fun destroy() {
    editor = null
    eventDispatcherJob?.cancel(CancellationException("Cancellation requested"))
  }
}