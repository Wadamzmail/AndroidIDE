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

	@Test
	fun `a color scheme is copied before a newer version replaces it`() {
		val schemes = temp.newFolder("editor", "schemes")
		val scheme = File(schemes, "dracula").apply { mkdirs() }
		File(scheme, "scheme.prop").writeText("scheme.version=15\n")
		File(scheme, "java.json").writeText("edited")

		assertThat(ToolsManager.backupScheme(scheme)).isTrue()

		assertThat(File(temp.root, "editor/schemes-backup/dracula-15/java.json").readText()).isEqualTo("edited")
		assertThat(schemes.list()).asList().containsExactly("dracula")
		assertThat(File(scheme, "java.json").readText()).isEqualTo("edited")

		// The app stopped after it replaced one of the files
		File(scheme, "java.json").writeText("new")
		assertThat(ToolsManager.backupScheme(scheme)).isTrue()
		assertThat(File(temp.root, "editor/schemes-backup/dracula-15/java.json").readText()).isEqualTo("edited")
	}

	@Test
	fun `a color scheme that cannot be copied is not replaced`() {
		val scheme = temp.newFolder("editor", "schemes", "dracula")
		File(scheme, "scheme.prop").writeText("scheme.version=15\n")
		File(temp.root, "editor/schemes-backup").writeText("not a directory")

		assertThat(ToolsManager.backupScheme(scheme)).isFalse()
	}
}
