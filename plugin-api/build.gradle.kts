import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
	alias(libs.plugins.android.library)
	alias(libs.plugins.kotlin.parcelize)
}

android {
	namespace = "${BuildConfig.PACKAGE_NAME}.plugins.api"
}

kotlin {
	compilerOptions {
		// Emit metadata every supported on-device Kotlin compiler can read (<= 2.0.0), so a
		// device still on an older bundled toolchain keeps working after a KOTLIN_VERSION bump.
		// This jar ships in the plugin-api coordinate on-device plugins compile against.
		apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
		languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
		jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.ENABLE)
	}
}

dependencies {
	// Only include Android context for basic Android functionality
	compileOnly(libs.plugin.api.appcompat)
	compileOnly(libs.plugin.api.fragment.ktx)
	compileOnly(libs.plugin.api.material)

	api(libs.plugin.api.coroutines.core)

	// Not compileOnly: these classes run in the host's process.
	implementation(libs.tooling.slf4j)

	// Reads AI plugins' prompt config (ai.prompt.PromptConfigLoader).
	implementation(libs.snakeyaml.engine)

	testImplementation(libs.tests.junit)
	testImplementation(libs.tests.robolectric)
	testImplementation(libs.tests.google.truth)
	testRuntimeOnly(libs.plugin.api.fragment.ktx)
}

tasks.register<Copy>("createPluginApiJar") {
	dependsOn("assembleRelease")
	from(layout.buildDirectory.file("intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"))
	into(layout.buildDirectory.dir("libs"))
	rename { "plugin-api-1.0.0.jar" }
}
