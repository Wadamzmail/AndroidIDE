import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
	id("com.android.library")
	id("kotlin-android")
}

android {
	namespace = "${BuildConfig.PACKAGE_NAME}.lsp.indexing"
}

dependencies {
	api(libs.androidx.annotation)
	api(libs.androidx.sqlite.ktx)
	api(projects.cogoSqlite)
	api(libs.kotlinx.coroutines.core)

	api(projects.logging.logger)
	implementation(projects.utilities.shared)

	testImplementation(projects.testing.unitTest)
	testImplementation(libs.androidx.sqlite.framework)
	testImplementation(libs.tests.kotlinx.coroutines)
	
	androidTestImplementation(libs.tests.androidx.junit)
	androidTestImplementation(libs.tests.androidx.test.core)
	androidTestImplementation(libs.tests.androidx.test.runner)
}
