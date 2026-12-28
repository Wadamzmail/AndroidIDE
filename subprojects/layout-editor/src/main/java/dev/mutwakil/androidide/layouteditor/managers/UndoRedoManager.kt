package dev.mutwakil.androidide.layouteditor.managers

import android.view.MenuItem

/** UndoRedoManager class is used to add XML to history and Undo/Redo the previous changes.  */
class UndoRedoManager(
  /** MenuItem for Undo Button  */
  private val btnUndo: MenuItem?,
  /** MenuItem for Redo Button  */
  private val btnRedo: MenuItem?
) {
  /** Max size of the history  */
  private val maxSize = 20

  /** History list to store the XMLs  */
  private val history = arrayListOf<String>()

  /** Index to track the current history  */
  private var index = 0

  /** Forgets the history and starts it from [xml], the layout as it was opened. */
  fun reset(xml: String) {
    history.clear()
    history.add(xml)
    index = 0
    updateButtons()
  }

  /**
   * Add XML to the history, after the state shown now. What was undone before it is dropped, since
   * the change was not made on top of it.
   *
   * @param xml XML string to add to history
   */
  fun addToHistory(xml: String) {
    if (matchesCurrent(xml)) return
    if (isRedoEnabled) history.subList(index + 1, history.size).clear()
    history.add(xml)
    if (history.size == maxSize) {
      history.removeAt(0)
    }
    index = history.size - 1
    updateButtons()
  }

  /**
   * To get the previous XML from the history
   *
   * @return Previous XML from the history
   */
  fun undo(): String {
    if (index > 0) {
      index--
      updateButtons()
      return history[index]
    }
    return ""
  }

  /**
   * To get the next XML from the history
   *
   * @return Next XML from the history
   */
  fun redo(): String {
    if (index < history.size - 1) {
      index++
      updateButtons()
      return history[index]
    }
    return ""
  }

  /** To update the button's enabled state  */
  fun updateButtons() {
    if (btnRedo == null || btnUndo == null) return
    btnUndo.icon!!.alpha = if (isUndoEnabled) 255 else 130
    btnUndo.setEnabled(isUndoEnabled)
    btnRedo.icon!!.alpha = if (isRedoEnabled) 255 else 130
    btnRedo.setEnabled(isRedoEnabled)
  }

  val isUndoEnabled: Boolean
    /**
     * To check if Undo is enabled or not
     *
     * @return true if undo is enabled
     */
    get() = history.size > 1 && index > 0
  val isRedoEnabled: Boolean
    /**
     * To check if Redo is enabled or not
     *
     * @return true if redo is enabled
     */
    get() = index < history.size - 1

  /** Whether [xml] is the state shown now, so that there is nothing to add. */
  private fun matchesCurrent(xml: String): Boolean = history.getOrNull(index) == xml
}
