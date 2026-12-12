import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
    id("com.android.library")
    id("kotlin-android")
}

android {
    namespace = "${BuildConfig.PACKAGE_NAME}.markdown.previewer"

    buildFeatures {
        viewBinding = true
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.common.kotlin.coroutines.android)
    implementation(projects.core.common)
    implementation(projects.editor.impl)
    implementation(projects.editor.api)
    implementation(projects.core.resources)
    implementation(projects.logging.logger)
    implementation(projects.subprojects.projects)
    implementation(projects.tooling.api)
    implementation("androidx.webkit:webkit:1.9.0")
}