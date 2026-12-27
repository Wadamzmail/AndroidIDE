package dev.mutwakil.androidide.templates.plugin

import android.content.Context
import android.graphics.BitmapFactory
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.mutwakil.androidide.project.manager.builder.LanguageType
import dev.mutwakil.androidide.roomData.recentproject.RecentProject
import dev.mutwakil.androidide.templates.AtcInterface
import dev.mutwakil.androidide.templates.android.Template
import dev.mutwakil.androidide.templates.android.TemplateOptions
import dev.mutwakil.androidide.templates.impl.zip.CgtProjectConfig
import dev.mutwakil.androidide.templates.impl.zip.CgtTemplateInfo
import dev.mutwakil.androidide.templates.impl.zip.CgtTemplateReader
import dev.mutwakil.androidide.templates.impl.zip.CgtTemplateRenderer
import dev.mutwakil.androidide.utils.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.coroutines.resume

private const val GRADLE_ASSETS = "EmptyActivity/gradle"

/** A template of a `.cgt` archive in the templates folder, where plugins install theirs. */
class CgtTemplate(
	private val info: CgtTemplateInfo,
) : Template {
	companion object {
		private val log = LoggerFactory.getLogger(CgtTemplate::class.java)

		/** Read on every call, so that templates a plugin adds or removes show the next time. */
		fun installed(): List<CgtTemplate> {
			val directory = Environment.TEMPLATES_DIR ?: return emptyList()
			return CgtTemplateReader.readAll(directory).map(::CgtTemplate)
		}
	}

	override val displayName: String
		get() = info.name

	override val templateType = Template.TemplateType.OTHER

	val defaultAppName: String?
		get() = info.meta.defaultAppName

	fun thumbnail() = info.thumbnail?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

	override suspend fun create(
		context: Context,
		listener: AtcInterface.TemplateCreationListener?,
		options: TemplateOptions,
	) {
		val userValues =
			withContext(Dispatchers.Main) { askUserValues(context) }
				?: return withContext(Dispatchers.Main) { listener?.onCreationCancelled() ?: Unit }
		val projectDir = File(options.saveLocation, options.projectName)
		val language = if (options.languageType == LanguageType.JAVA) "java" else "kotlin"
		val error =
			withContext(Dispatchers.IO) {
				try {
					CgtTemplateRenderer(context.codeCacheDir).render(
						info,
						CgtProjectConfig(
							projectName = options.projectName,
							projectDir = projectDir,
							packageName = options.packageId,
							language = language,
							minSdk = options.minSdk,
							userValues = userValues,
						),
					)
					addGradleWrapper(context, projectDir)
					null
				} catch (e: Exception) {
					log.error("Failed to create a project from {}", info.archive, e)
					e.message ?: e.toString()
				}
			}
		withContext(Dispatchers.Main) {
			if (error != null) {
				listener?.onTemplateCreated(false, error)
				return@withContext
			}
			val now = System.currentTimeMillis().toString()
			listener?.onTemplateCreated(
				true,
				"",
				projectDir,
				RecentProject(
					name = options.projectName,
					createdAt = now,
					location = projectDir.path,
					lastModified = now,
					templateName = displayName,
					language = options.languageType.dirName ?: "unknown",
				),
			)
		}
	}

	/** Asks for the template's own parameters. Null if the user cancels. */
	private suspend fun askUserValues(context: Context): Map<String, Any>? {
		val user = info.meta.parameters?.user
		val texts = user?.text.orEmpty().filter { !it.identifier.isNullOrBlank() }
		val checkboxes = user?.checkbox.orEmpty().filter { !it.identifier.isNullOrBlank() }
		if (texts.isEmpty() && checkboxes.isEmpty()) return emptyMap()

		val padding = (20 * context.resources.displayMetrics.density).toInt()
		val container =
			LinearLayout(context).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(padding, padding / 2, padding, 0)
			}
		val fields =
			texts.map { parameter ->
				val field =
					EditText(context).apply {
						hint = parameter.label ?: parameter.identifier
						inputType = InputType.TYPE_CLASS_TEXT
						setText(parameter.default.orEmpty())
					}
				container.addView(field)
				parameter.identifier!! to field
			}
		val boxes =
			checkboxes.map { parameter ->
				val box =
					CheckBox(context).apply {
						text = parameter.label ?: parameter.identifier
						isChecked = parameter.default == true
					}
				container.addView(box)
				parameter.identifier!! to box
			}

		return suspendCancellableCoroutine { continuation ->
			var accepted = false
			val dialog =
				MaterialAlertDialogBuilder(context)
					.setTitle(displayName)
					.setView(ScrollView(context).apply { addView(container) })
					.setPositiveButton(android.R.string.ok) { _, _ -> accepted = true }
					.setNegativeButton(android.R.string.cancel, null)
					.create()
			dialog.setOnDismissListener {
				val values =
					if (accepted) {
						fields.associate { it.first to (it.second.text.toString() as Any) } +
							boxes.associate { it.first to (it.second.isChecked as Any) }
					} else {
						null
					}
				continuation.resume(values)
			}
			continuation.invokeOnCancellation { dialog.dismiss() }
			dialog.show()
		}
	}

	/** An archive need not carry a Gradle wrapper; the IDE's own one is added then. */
	private fun addGradleWrapper(
		context: Context,
		projectDir: File,
	) {
		val files =
			listOf("gradlew", "gradlew.bat") +
				context.assets
					.list("$GRADLE_ASSETS/wrapper")
					.orEmpty()
					.map { "gradle/wrapper/$it" }
		for (path in files) {
			val target = File(projectDir, path)
			if (target.exists()) continue
			target.parentFile?.mkdirs()
			try {
				context.assets.open("$GRADLE_ASSETS/${path.removePrefix("gradle/")}").use { input ->
					target.outputStream().use { input.copyTo(it) }
				}
				if (path == "gradlew") target.setExecutable(true, false)
			} catch (e: Exception) {
				log.warn("Could not add {} to the project", path, e)
			}
		}
	}
}
