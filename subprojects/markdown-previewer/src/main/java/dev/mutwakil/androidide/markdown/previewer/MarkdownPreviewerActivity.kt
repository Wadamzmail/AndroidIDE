
package dev.mutwakil.androidide.markdown.previewer

import android.view.View
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import dev.mutwakil.androidide.app.BaseIDEActivity
import dev.mutwakil.androidide.markdown.previewer.databinding.ActivityMarkdownPreviewerBinding
import dev.mutwakil.androidide.markdown.previewer.fragments.MarkdownPreviewFragment
import dev.mutwakil.androidide.markdown.previewer.viewmodel.MarkdownPreviewViewModel
import java.io.File

class MarkdownPreviewerActivity : BaseIDEActivity() {

    private var binding: ActivityMarkdownPreviewerBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadFragment(MarkdownPreviewFragment(),R.id.markdownPreviewerContainer)
    }
    
    override fun bindLayout(): View {
        this.binding = ActivityMarkdownPreviewerBinding.inflate(layoutInflater)
        return binding!!.root
    }
      
    override fun onDestroy() {
        super.onDestroy()
        if(!isChangingConfigurations) dispose()
        this.binding = null
    }

    companion object {
        private const val EXTRA_SOURCE_CODE = "source_code"
        private const val EXTRA_FILE_PATH = "file_path"
        
        private val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "mdown", "mkd", "mkdn")
        private val HTML_EXTENSIONS = setOf("html", "htm", "xhtml")
        val SUPPORTED_EXTENSIONS = MARKDOWN_EXTENSIONS + HTML_EXTENSIONS
        
        fun isMarkdownFile(file: File): Boolean = 
            MARKDOWN_EXTENSIONS.contains(file.extension.lowercase())
        
        fun isHtmlFile(file: File): Boolean = 
            HTML_EXTENSIONS.contains(file.extension.lowercase())
        
        fun isSupportedFile(file: File): Boolean = 
            SUPPORTED_EXTENSIONS.contains(file.extension.lowercase())
        
        fun dispose() {
            android.util.Log.i("MarkdownPreviewer","MarkdownPreviewerPlugin: Disposing plugin")
            PreviewState.consumePendingFile()
            PreviewState.consumePendingUri()
            MarkdownPreviewViewModel.reset()
        }   

        fun start(context: Context, sourceCode: String? = null, filePath: String? = null) {
            val intent = Intent(context, MarkdownPreviewerActivity::class.java).apply {
                putExtra(EXTRA_SOURCE_CODE, sourceCode)
                putExtra(EXTRA_FILE_PATH, filePath)
            }
            PreviewState.pendingFilePath = filePath
            context.startActivity(intent)
        }
    }
}

object PreviewState {
    @Volatile
    var pendingFilePath: String? = null

    @Volatile
    var pendingUri: android.net.Uri? = null

    fun consumePendingFile(): String? {
        val path = pendingFilePath
        pendingFilePath = null
        return path
    }

    fun consumePendingUri(): android.net.Uri? {
        val uri = pendingUri
        pendingUri = null
        return uri
    }
}