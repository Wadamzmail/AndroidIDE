package dev.mutwakil.androidide.lsp.java.compiler

import com.google.common.truth.Truth.assertThat
import openjdk.tools.javac.code.Source.Feature
import org.junit.Test

class JavaLanguageLevelTest {
	private fun version(sourceCompatibility: String?) = JavaLanguageLevel.of(sourceCompatibility, false).version

	@Test
	fun `versions are read in every form Gradle writes them`() {
		assertThat(listOf("1.8", "8", "11", "17", "VERSION_21", "VERSION_1_8", "JDK_17", null, "", "x").map(::version))
			.containsExactly(8, 8, 11, 17, 21, 8, 17, 11, 11, 11)
			.inOrder()
	}

	@Test
	fun `versions stay within what javac compiles`() {
		assertThat(version("1.7")).isEqualTo(8)
		assertThat(version("25")).isEqualTo(21)
	}

	@Test
	fun `preview features are enabled for javac's own release only`() {
		assertThat(JavaLanguageLevel.of("17", true).compilerOptions()).doesNotContain("--enable-preview")
		assertThat(JavaLanguageLevel.of("21", true).compilerOptions()).contains("--enable-preview")
		assertThat(JavaLanguageLevel.of("21", false).supports(Feature.UNNAMED_VARIABLES)).isFalse()
		assertThat(JavaLanguageLevel.of("21", true).supports(Feature.UNNAMED_VARIABLES)).isTrue()
		assertThat(JavaLanguageLevel.of("22", false).supports(Feature.UNNAMED_VARIABLES)).isTrue()
	}

	@Test
	fun `features need the release that made them final`() {
		assertThat(JavaLanguageLevel(16).supports(Feature.RECORDS)).isTrue()
		assertThat(JavaLanguageLevel(16).supports(Feature.SEALED_CLASSES)).isFalse()
		assertThat(JavaLanguageLevel(17).supports(Feature.PATTERN_SWITCH)).isFalse()
		assertThat(JavaLanguageLevel(21).supports(Feature.RECORD_PATTERNS)).isTrue()
	}
}
