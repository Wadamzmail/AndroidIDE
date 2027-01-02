package dev.mutwakil.androidide

import android.app.Activity
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup.LayoutParams
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.itsaky.androidide.treesitter.TreeSitter
import dev.mutwakil.androidide.activities.MainActivity
import dev.mutwakil.androidide.activities.OnboardingActivity
import dev.mutwakil.androidide.editor.language.treesitter.JavaLanguage
import dev.mutwakil.androidide.editor.language.treesitter.KotlinLanguage
import dev.mutwakil.androidide.editor.language.treesitter.TSLanguageRegistry
import dev.mutwakil.androidide.editor.ui.IDEEditor
import dev.mutwakil.androidide.testing.android.getActivityInStage
import dev.mutwakil.androidide.testing.android.launchAndroidIDE
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What only a device shows: that the app starts, and that its native libraries and the files that it
 * installs work together in the editor. Expects a device in dark mode.
 */
@RunWith(AndroidJUnit4::class)
class AppOnDeviceTest {
	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private lateinit var activity: Activity
	private val openEditors = mutableListOf<IDEEditor>()

	@Before
	fun launch() {
		launchAndroidIDE(fromLauncher = false)
		activity =
			waitFor({ "a screen of the app" }) {
				getActivityInStage<Activity>(Stage.RESUMED)?.takeIf { it is OnboardingActivity || it is MainActivity }
			}
	}

	@After
	fun closeEditors() = onMain { openEditors.forEach { it.release() } }

	@Test
	fun appStarts() {
		screenshot("app")
		assertThat(activity.isFinishing).isFalse()
	}

	@Test
	fun kotlinHasItsColors() {
		val editor =
			openEditor(
				"Sample.kt",
				"""
				class Sample {
					fun greet(name: String) = "Hi"
				}
				""".trimIndent(),
			)

		editor.awaitColor(line = 0, text = "class", KEYWORD)
		editor.awaitColor(line = 1, text = "greet", FUNCTION)
		editor.awaitColor(line = 1, text = "\"Hi\"", STRING)
		screenshot("kotlin")
	}

	@Test
	fun javaHasItsColors() {
		val editor =
			openEditor(
				"Sample.java",
				"""
				public class Sample {
					String greet(String name) { return "Hi"; }
				}
				""".trimIndent(),
			)

		editor.awaitColor(line = 0, text = "public", KEYWORD)
		editor.awaitColor(line = 1, text = "greet", FUNCTION)
		editor.awaitColor(line = 1, text = "\"Hi\"", STRING)
		screenshot("java")
	}

	/** The project screen does this before it opens files. */
	private fun registerLanguages() {
		TreeSitter.loadLibrary()
		TSLanguageRegistry.instance.registerIfNeeded(JavaLanguage.TS_TYPE, JavaLanguage.FACTORY)
		TSLanguageRegistry.instance.registerIfNeeded(KotlinLanguage.TS_TYPE_KT, KotlinLanguage.FACTORY)
	}

	/** Shows an editor over the current screen, as the project screen needs the build tools installed. */
	private fun openEditor(
		name: String,
		text: String,
	): IDEEditor {
		registerLanguages()
		val file = File(activity.cacheDir, name).apply { writeText(text) }
		return onMain {
			IDEEditor(activity).also { editor ->
				activity.setContentView(FrameLayout(activity).apply { addView(editor, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT) })
				editor.setText(text)
				// The app installs its color schemes while the first test begins, and tells the editors that have
				// a file to read them again.
				editor.setFile(file)
				editor.setupLanguage(file)
				openEditors += editor
			}
		}
	}

	private fun IDEEditor.awaitColor(
		line: Int,
		text: String,
		color: Int,
	) {
		var found: Int? = null
		waitFor({ "$text in ${hex(color)}, but it is ${hex(found)}" }) {
			found = onMain { colorOf(line, text) }
			found?.takeIf { it == color }
		}
	}

	private fun hex(color: Int?) = color?.let { "#%08x".format(it) } ?: "without a color"

	/** The emulator translates the native code of the app, and is slow on its first start. */
	private fun <T : Any> waitFor(
		what: () -> String,
		get: () -> T?,
	): T {
		val end = SystemClock.uptimeMillis() + TIMEOUT_MS
		while (SystemClock.uptimeMillis() < end) {
			get()?.let { return it }
			Thread.sleep(100)
		}
		throw AssertionError("Waited for ${what()}")
	}

	private fun IDEEditor.colorOf(
		line: Int,
		text: String,
	): Int? {
		val column = getText().getLineString(line).indexOf(text)
		assertWithMessage("$text on line $line").that(column).isAtLeast(0)
		val span = getSpansForLine(line).lastOrNull { it.column <= column } ?: return null
		return colorScheme.getColor(span.foregroundColorId)
	}

	private fun screenshot(name: String) {
		instrumentation.waitForIdleSync()
		// The colors are drawn in a later frame than the one that they are ready in
		Thread.sleep(500)
		val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
		val image = instrumentation.uiAutomation.takeScreenshot() ?: return
		File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
	}

	private fun <T> onMain(action: () -> T): T {
		var result: Result<T>? = null
		instrumentation.runOnMainSync { result = runCatching(action) }
		return result!!.getOrThrow()
	}

	private companion object {
		const val TIMEOUT_MS = 90_000L

		// Of the scheme "Android Studio - Dark", the default one
		const val KEYWORD = 0xFFCF8E6D.toInt()
		const val FUNCTION = 0xFF56A8F5.toInt()
		const val STRING = 0xFF6AAB73.toInt()
	}
}
