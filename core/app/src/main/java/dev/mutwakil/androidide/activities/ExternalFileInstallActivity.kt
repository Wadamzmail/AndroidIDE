package dev.mutwakil.androidide.activities

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.mutwakil.androidide.app.IDEActivity
import dev.mutwakil.androidide.repositories.templateArchiveFile
import dev.mutwakil.androidide.resources.R
import dev.mutwakil.androidide.templates.impl.zip.AitFormat
import dev.mutwakil.androidide.templates.impl.zip.AitTemplateReader
import dev.mutwakil.androidide.utils.Environment
import dev.mutwakil.androidide.utils.PLUGIN_ARCHIVE_EXTENSION
import dev.mutwakil.androidide.utils.UriFileImporter
import dev.mutwakil.androidide.utils.flashError
import dev.mutwakil.androidide.utils.flashSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Receives a `.aip` or `.ait` opened from outside the app. A plugin is handed to the plugin manager,
 * which confirms and installs it; a template archive is confirmed and installed here.
 */
class ExternalFileInstallActivity : IDEActivity() {
	private var tempFile: File? = null

	override fun bindLayout(): View = FrameLayout(this)

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val uri = intent?.data
		if (uri == null) finish() else receive(uri)
	}

	override fun onDestroy() {
		super.onDestroy()
		tempFile?.delete()
	}

	private fun receive(uri: Uri) {
		lifecycleScope.launch {
			val name = withContext(Dispatchers.IO) { UriFileImporter.getDisplayName(contentResolver, uri) }.orEmpty()
			when (name.substringAfterLast('.', "").lowercase()) {
				PLUGIN_ARCHIVE_EXTENSION -> forwardPlugin(uri)
				AitFormat.EXTENSION -> inspectTemplates(uri, name.substringBeforeLast('.'))
				else -> fail(getString(R.string.msg_unsupported_install_file))
			}
		}
	}

	private fun forwardPlugin(uri: Uri) {
		startActivity(
			Intent(this, PluginManagerActivity::class.java)
				.setAction(Intent.ACTION_VIEW)
				.setData(uri)
				.addFlags(
					Intent.FLAG_GRANT_READ_URI_PERMISSION or
						Intent.FLAG_ACTIVITY_CLEAR_TOP or
						Intent.FLAG_ACTIVITY_SINGLE_TOP,
				),
		)
		finish()
	}

	private suspend fun inspectTemplates(
		uri: Uri,
		baseName: String,
	) {
		// a cold start gets here before the application has set up its directories
		repeat(SETUP_WAIT_ATTEMPTS) {
			if (Environment.TEMPLATES_DIR == null) delay(SETUP_WAIT_INTERVAL_MS)
		}
		val directory = Environment.TEMPLATES_DIR ?: return fail(getString(R.string.msg_ide_setup_incomplete))

		val (file, templates) =
			withContext(Dispatchers.IO) {
				val file = File.createTempFile("incoming", ".${AitFormat.EXTENSION}", cacheDir)
				tempFile = file
				val templates =
					runCatching {
						UriFileImporter.copyUriToFile(contentResolver, uri, file) { IllegalStateException("Cannot open file") }
						AitTemplateReader.read(file)
					}.onFailure { log.warn("Invalid template archive", it) }
						.getOrDefault(emptyList())
				file to templates
			}
		if (templates.isEmpty()) return fail(getString(R.string.msg_invalid_template_archive))

		val target = templateArchiveFile(directory, safeName(baseName))
		val names = templates.joinToString { it.name }
		val dialog =
			MaterialAlertDialogBuilder(this)
				.setTitle(R.string.title_install_templates)
				.setOnCancelListener { finish() }
				.setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
		if (target.exists()) {
			dialog
				.setMessage(getString(R.string.msg_templates_name_conflict, target.nameWithoutExtension, names))
				.setPositiveButton(R.string.action_overwrite_file) { _, _ -> install(file, target) }
				.setNeutralButton(R.string.rename) { _, _ -> askNewName(file, target) }
		} else {
			dialog
				.setMessage(getString(R.string.msg_install_templates_confirm, names))
				.setPositiveButton(R.string.action_install_file) { _, _ -> install(file, target) }
		}
		dialog.show()
	}

	private fun askNewName(
		file: File,
		existing: File,
	) {
		val directory = existing.parentFile ?: return finish()
		var index = 2
		while (templateArchiveFile(directory, "${existing.nameWithoutExtension} ($index)").exists()) index++
		val input = EditText(this).apply { setText("${existing.nameWithoutExtension} ($index)") }
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.rename)
			.setView(input)
			.setOnCancelListener { finish() }
			.setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
			.setPositiveButton(R.string.action_install_file) { _, _ ->
				val target = templateArchiveFile(directory, safeName(input.text.toString()))
				if (target.exists()) askNewName(file, target) else install(file, target)
			}.show()
	}

	private fun install(
		file: File,
		target: File,
	) {
		lifecycleScope.launch {
			val result = withContext(Dispatchers.IO) { runCatching { file.copyTo(target, overwrite = true) } }
			result.onFailure {
				log.error("Could not install {}", target, it)
				return@launch fail(getString(R.string.msg_templates_install_failed))
			}
			flashSuccess(getString(R.string.msg_templates_installed, target.nameWithoutExtension))
			delay(MESSAGE_MS)
			finish()
		}
	}

	private suspend fun fail(message: String) {
		flashError(message)
		delay(MESSAGE_MS)
		finish()
	}

	private fun safeName(name: String) =
		name
			.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_")
			.trim()
			.trimStart('.')
			.ifEmpty { "templates" }

	companion object {
		/** Installs the `.aip` or `.ait` at [uri] from inside the app, with the same questions. */
		fun intent(
			context: Context,
			uri: Uri,
		): Intent =
			Intent(context, ExternalFileInstallActivity::class.java)
				.setAction(Intent.ACTION_VIEW)
				.setData(uri)
				.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

		private val log = LoggerFactory.getLogger(ExternalFileInstallActivity::class.java)

		private const val SETUP_WAIT_ATTEMPTS = 20
		private const val SETUP_WAIT_INTERVAL_MS = 400L
		private const val MESSAGE_MS = 2000L
	}
}
