plugins {
	alias(libs.plugins.android.library)
}

android {
	namespace = "dev.mutwakil.androidide.git.core"
}

dependencies {
	implementation(libs.androidx.core.ktx)
	implementation(libs.androidx.appcompat)
	implementation(libs.google.material)
	implementation(libs.git.jgit)
	coreLibraryDesugaring(libs.androidx.libDesugaring)
	implementation(libs.common.kotlin.coroutines.core)
	implementation(libs.common.kotlin.coroutines.android)
	implementation(libs.androidx.lifecycle.viewmodel.ktx)
	implementation(libs.androidx.security.crypto)

	testImplementation(libs.tests.junit)
	testImplementation(libs.tests.google.truth)
	testImplementation(libs.tests.kotlinx.coroutines)
	testImplementation(libs.tests.mockk)
	androidTestImplementation(libs.tests.androidx.junit)
	androidTestImplementation(libs.tests.androidx.espresso.core)
}
