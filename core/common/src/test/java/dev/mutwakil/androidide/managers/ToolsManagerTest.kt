package dev.mutwakil.androidide.managers

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** An update of the app must replace what the version before it extracted. */
class ToolsManagerTest {
	@get:Rule
	val temp = TemporaryFolder()

	@Test
	fun `a file from before the last install is extracted again`() {
		val file = temp.newFile().apply { setLastModified(1_000_000L) }

		assertThat(ToolsManager.isOlderThanInstall(file, 2_000_000L)).isTrue()
		assertThat(ToolsManager.isOlderThanInstall(file, 500_000L)).isFalse()
	}

	@Test
	fun `a missing file is extracted`() {
		assertThat(ToolsManager.isOlderThanInstall(File(temp.root, "missing.jar"), 0L)).isTrue()
	}

	private fun scheme(
		path: String,
		version: Int,
		java: String,
	) = File(temp.root, path).apply {
		mkdirs()
		File(this, "scheme.prop").writeText("scheme.version=$version\n")
		File(this, "java.json").writeText(java)
	}

	private fun java(path: String) = File(temp.root, "$path/java.json").readText()

	@Test
	fun `a color scheme that is replaced is kept in the backups`() {
		val installed = scheme("editor/schemes/dracula", 15, "edited")

		assertThat(ToolsManager.installScheme(scheme("editor/schemes-staged/dracula", 16, "new"), installed)).isTrue()

		assertThat(java("editor/schemes/dracula")).isEqualTo("new")
		assertThat(java("editor/schemes-backup/dracula-15")).isEqualTo("edited")
		assertThat(File(temp.root, "editor/schemes").list()).asList().containsExactly("dracula")
	}

	@Test
	fun `a backup of the same version is not overwritten`() {
		val installed = scheme("editor/schemes/dracula", 15, "edited again")
		scheme("editor/schemes-backup/dracula-15", 15, "edited")

		ToolsManager.installScheme(scheme("editor/schemes-staged/dracula", 16, "new"), installed)

		assertThat(java("editor/schemes-backup/dracula-15")).isEqualTo("edited")
		assertThat(java("editor/schemes-backup/dracula-15-2")).isEqualTo("edited again")
	}

	@Test
	fun `a color scheme is installed where there is none`() {
		val installed = File(temp.root, "editor/schemes/dracula")

		assertThat(ToolsManager.installScheme(scheme("editor/schemes-staged/dracula", 16, "new"), installed)).isTrue()
		assertThat(java("editor/schemes/dracula")).isEqualTo("new")
		assertThat(File(temp.root, "editor/schemes-backup").exists()).isFalse()
	}

	@Test
	fun `a color scheme that cannot be kept is not replaced`() {
		val installed = scheme("editor/schemes/dracula", 15, "edited")
		File(temp.root, "editor/schemes-backup").writeText("not a directory")

		assertThat(ToolsManager.installScheme(scheme("editor/schemes-staged/dracula", 16, "new"), installed)).isFalse()
		assertThat(java("editor/schemes/dracula")).isEqualTo("edited")
	}

	@Test
	fun `the old color scheme comes back if the new one cannot be put there`() {
		val installed = scheme("editor/schemes/dracula", 15, "edited")

		assertThat(ToolsManager.installScheme(File(temp.root, "editor/schemes-staged/missing"), installed)).isFalse()

		assertThat(java("editor/schemes/dracula")).isEqualTo("edited")
		assertThat(File(temp.root, "editor/schemes-backup").list()).isEmpty()
	}
}
