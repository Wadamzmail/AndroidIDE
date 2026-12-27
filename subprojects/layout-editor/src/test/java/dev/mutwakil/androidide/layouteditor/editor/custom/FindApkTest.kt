package dev.mutwakil.androidide.layouteditor.editor.custom

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FindApkTest {
	@get:Rule
	val project = TemporaryFolder()

	private fun file(
		path: String,
		modified: Long = 1_000,
	) = File(project.root, path).apply {
		parentFile!!.mkdirs()
		writeText("")
		setLastModified(modified)
	}

	@Before
	fun createProject() {
		file("settings.gradle.kts")
	}

	@Test
	fun `nothing is found before the first build`() {
		assertThat(ProjectViews.findApk(file("app/src/main/res/layout/main.xml"))).isNull()
	}

	@Test
	fun `the module's newest debug APK is used`() {
		val layout = file("app/src/main/res/layout/main.xml")
		file("app/build/outputs/apk/debug/old.apk", 1_000)
		val expected = file("app/build/outputs/apk/debug/app-debug.apk", 5_000)
		file("app/build/outputs/apk/release/app-release.apk", 9_000)
		file("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", 9_000)

		assertThat(ProjectViews.findApk(layout)).isEqualTo(expected)
	}

	@Test
	fun `a layout in a library uses the app's APK`() {
		val layout = file("libs/ui/src/main/res/layout/row.xml")
		val expected = file("app/build/outputs/apk/free/debug/app-free-debug.apk")

		assertThat(ProjectViews.findApk(layout)).isEqualTo(expected)
	}
}
