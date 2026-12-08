package dev.mutwakil.androidide.compose.preview

/**
 * Hands the current file + source from the toolbar/menu action to [ComposePreviewFragment]
 * across the openPluginScreen boundary (which carries no Bundle). Mirrors the
 * SketchToUiState pattern used by Sketch-to-UI.
 */
object ComposePreviewState {

    @Volatile
    var filePath: String? = null
        private set

    @Volatile
    var sourceCode: String? = null
        private set

    fun set(filePath: String?, sourceCode: String?) {
        this.filePath = filePath
        this.sourceCode = sourceCode
    }
}