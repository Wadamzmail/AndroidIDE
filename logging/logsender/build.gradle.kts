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


import dev.mutwakil.androidide.plugins.NoDesugarPlugin
import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.maven.publish)
}

apply {
  plugin(NoDesugarPlugin::class.java)
}


description = "LogSender is used to read logs from applications built with AndroidIDE"

android {
  namespace = "${BuildConfig.PACKAGE_NAME}.logsender"

  // Not BuildConfig.COMPILE_SDK: the AAR asks every project that uses it for at least this version.
  compileSdk = 36

  defaultConfig {
    minSdk = 16

    vectorDrawables {
      useSupportLibrary = true
    }
  }

  compileOptions {
    isCoreLibraryDesugaringEnabled = false
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }

  buildFeatures.apply {
    aidl = true
    viewBinding = false
  }
}

dependencies {
  testImplementation(libs.tests.junit)
  testImplementation(libs.tests.robolectric)
  testImplementation(libs.tests.google.truth)
}

afterEvaluate {
  extensions.configure<PublishingExtension>("publishing") {
    publications.withType<MavenPublication>().configureEach {
      pom {
        description.set(project.description)
      }
    }
  }
}