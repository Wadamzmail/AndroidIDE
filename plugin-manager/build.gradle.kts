import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
	id("com.android.library")
	id("kotlin-android")
}

android {
	namespace = "${BuildConfig.PACKAGE_NAME}.plugins.manager"

	lint {
		abortOnError = false
	}
}

kotlin {
	compilerOptions {
		optIn.add("dev.mutwakil.androidide.plugins.base.InternalPluginApi")
	}
}

dependencies {
	api(projects.pluginApi)

	implementation(projects.core.actions)
	implementation(projects.core.common)
	implementation(projects.core.resources)
	implementation(projects.event.eventbus)
	implementation(projects.event.eventbusEvents)
	implementation(projects.logging.logger)
	implementation(projects.utilities.lookup)
	implementation(projects.utilities.preferences)
	implementation(projects.utilities.shared)
	implementation(projects.subprojects.pebble)
	implementation(projects.utilities.templatesApi)
	implementation(projects.subprojects.projects)
	implementation(projects.subprojects.projectModels)
	implementation(projects.tooling.api)

	implementation(libs.androidx.appcompat)
	implementation(libs.google.material)
	implementation(libs.gson.v2101)
	implementation(libs.commons.compress)
	implementation(libs.tukaani.xz)

	testImplementation(libs.tests.junit)
	testImplementation(libs.tests.google.truth)
	testImplementation(libs.tests.robolectric)
}
