
package dev.mutwakil.androidide.compose.preview

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import dev.mutwakil.androidide.compose.preview.databinding.ActivityComposePreviewBinding
import dev.mutwakil.androidide.ui.themes.IThemeManager

class ComposePreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityComposePreviewBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        IThemeManager.getInstance().applyTheme(this)

        binding = ActivityComposePreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(
                    R.id.composePreviewContainer,
                    ComposePreviewFragment()
                )
                .commit()
        }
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