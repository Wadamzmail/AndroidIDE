package dev.mutwakil.androidide.lsp.java.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.file.Paths

class KotlinStubFilesTest {
	@Test
	fun `only the files of the stub directories are stubs`() {
		assertThat(isKotlinStubFile(Paths.get("/p/app/.idea/completion/kotlin-stubs/a/B.java"))).isTrue()
		assertThat(isKotlinStubFile(Paths.get("/p/app/.idea/completion/kotlin-stubs-debug/a/B.java"))).isTrue()
		assertThat(isKotlinStubFile(Paths.get("/p/app/src/main/java/kotlin-stubs/B.java"))).isFalse()
	}
}
