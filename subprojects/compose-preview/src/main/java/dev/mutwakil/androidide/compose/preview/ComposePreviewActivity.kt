
package dev.mutwakil.androidide.compose.preview

import android.view.View
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import dev.mutwakil.androidide.app.BaseIDEActivity
import dev.mutwakil.androidide.compose.preview.databinding.ActivityComposePreviewBinding

class ComposePreviewActivity : BaseIDEActivity() {

    private var binding: ActivityComposePreviewBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            loadFragment(ComposePreviewFragment(),R.id.composePreviewContainer)
        }
    }
    
    override fun bindLayout(): View {
        this.binding = ActivityComposePreviewBinding.inflate(layoutInflater)
        return binding!!.root
    }
      
    override fun onDestroy() {
        super.onDestroy()
        this.binding = null
    }

    companion object {
        private const val EXTRA_SOURCE_CODE = "source_code"
        private const val EXTRA_FILE_PATH = "file_path"

        fun start(context: Context, sourceCode: String? = null, filePath: String? = null) {
            val intent = Intent(context, ComposePreviewActivity::class.java).apply {
                putExtra(EXTRA_SOURCE_CODE, sourceCode!!)
                putExtra(EXTRA_FILE_PATH, filePath!!)
            }
            context.startActivity(intent)
        }
    }
}