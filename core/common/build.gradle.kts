/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */


import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
    id("com.android.library")
    id("kotlin-android")
}

android {
    namespace = "${BuildConfig.PACKAGE_NAME}.common"
}

dependencies {
	// EditorDecorationRegistry exposes plugin-api types.
	api(projects.pluginApi)
    api(libs.common.editor)
    api(libs.common.lang3)
    api(libs.common.utilcode) {
        exclude(
            group = "org.jetbrains.kotlin",
            module = "kotlin-android-extensions-runtime"
        )
    }
    api(libs.google.guava)
    api(libs.google.material)
    
    api(libs.androidx.appcompat)
    api(libs.androidx.collection)
    api(libs.androidx.preference)
    api(libs.androidx.vectors)
    api(libs.androidx.animated.vectors)
    
    api(libs.androidx.core.ktx)
    api(libs.common.kotlin)
    
    api(libs.androidx.documentfile)

    api(projects.core.resources)
    api(projects.editor.lexers)
    api(projects.event.eventbusAndroid)
    api(projects.event.eventbusEvents)
    api(projects.logging.logger)
    api(projects.utilities.buildInfo)
    api(projects.utilities.flashbar)
    api(projects.utilities.shared)
    implementation(libs.composite.javac)

    testImplementation(libs.tests.junit)
    testImplementation(libs.tests.google.truth)
    testImplementation(libs.tests.robolectric)
}
