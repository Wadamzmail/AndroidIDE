package dev.mutwakil.androidide.plugins.tasks

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppBuildConfigSourceTest {
	private fun source(
		debuggable: Boolean,
		buildType: String,
	) = appBuildConfigSource("dev.mutwakil.androidide", debuggable, "dev.mutwakil.androidide", buildType)
		.substringAfter("*/\n")

	/** What AGP 9.3.1 generated for core:app, minus the two version fields. */
	private fun agp(
		debug: String,
		buildType: String,
	) = """
		|package dev.mutwakil.androidide;
		|
		|public final class BuildConfig {
		|  public static final boolean DEBUG = $debug;
		|  public static final String APPLICATION_ID = "dev.mutwakil.androidide";
		|  public static final String BUILD_TYPE = "$buildType";
		|}
		|
	""".trimMargin()

	@Test
	fun `a debuggable build matches AGP's, without the version`() {
		assertThat(source(debuggable = true, buildType = "debug"))
			.isEqualTo(agp("Boolean.parseBoolean(\"true\")", "debug"))
	}

	@Test
	fun `DEBUG is the constant false in a release build`() {
		assertThat(source(debuggable = false, buildType = "release")).isEqualTo(agp("false", "release"))
	}
}
