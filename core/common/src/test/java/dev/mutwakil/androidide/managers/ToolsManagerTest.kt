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
}
