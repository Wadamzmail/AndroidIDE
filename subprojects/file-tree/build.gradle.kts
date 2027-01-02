import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
	alias(libs.plugins.android.library)
}

android {
	namespace = "${BuildConfig.PACKAGE_NAME}.filetree"

	buildFeatures {
		viewBinding = true
	}

	testOptions {
		unitTests.isIncludeAndroidResources = true
	}
}

dependencies {
	implementation(libs.androidx.appcompat)
	implementation(libs.androidx.core.ktx)
	implementation(libs.androidx.recyclerview)
	implementation(libs.common.kotlin.coroutines.android)

	implementation(projects.core.resources)

	testImplementation(libs.tests.google.truth)
	testImplementation(libs.tests.junit)
	testImplementation(libs.tests.kotlinx.coroutines)
	testImplementation(libs.tests.robolectric)
}
