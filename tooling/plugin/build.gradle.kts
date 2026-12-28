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


import dev.mutwakil.androidide.build.config.AGP_VERSION_MINIMUM
import dev.mutwakil.androidide.build.config.BuildConfig
import dev.mutwakil.androidide.build.config.MVN_GROUP_ID
import dev.mutwakil.androidide.build.config.ProjectConfig
import org.gradle.api.artifacts.component.ProjectComponentIdentifier

plugins {
  id("java-gradle-plugin")
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.maven.publish)
}



description = "Gradle Plugin for projects that are built with AndroidIDE"

tasks.named<Test>("test") {
  useJUnitPlatform()
}

configurations {
  val androidBuildTool = create("androidBuildTool")

  getByName("compileOnly") {
    extendsFrom(androidBuildTool)
  }
  getByName("testImplementation") {
    extendsFrom(androidBuildTool)
  }
  findByName("integrationTestImplementation")?.run {
    extendsFrom(androidBuildTool)
  }
}

dependencies {
  implementation(projects.tooling.pluginConfig)
  implementation(projects.utilities.buildInfo)

  // use the AGP APIs from the minimum supported AGP version
  add("androidBuildTool", "com.android.tools.build:gradle:${AGP_VERSION_MINIMUM}")

  testImplementation(gradleTestKit())
  testImplementation(libs.tests.junit.jupiter)
  testImplementation(libs.tests.google.truth)
  testImplementation(projects.utilities.shared)

  testRuntimeOnly(libs.tests.junit.platformLauncher)
}

gradlePlugin {
  website.set(ProjectConfig.REPO_URL)
  vcsUrl.set(ProjectConfig.REPO_URL)

  plugins {
    create("initScriptPlugin") {
      id = "$MVN_GROUP_ID.init"
      implementationClass = "${BuildConfig.PACKAGE_NAME}.gradle.AndroidIDEInitScriptPlugin"
      displayName = "AndroidIDE Init Script Gradle Plugin"
      description = "Init script Gradle plugin for projects that are built with AndroidIDE"
      tags.set(setOf("androidide", "init"))
    }

    create("gradlePlugin") {
      id = MVN_GROUP_ID
      implementationClass = "${BuildConfig.PACKAGE_NAME}.gradle.AndroidIDEGradlePlugin"
      displayName = "AndroidIDE Gradle Plugin"
      description = "Gradle plugin for projects that are built with AndroidIDE"
      tags.set(setOf("androidide", "gradle"))
    }

    create("logsenderPlugin") {
      id = "$MVN_GROUP_ID.logsender"
      implementationClass = "${BuildConfig.PACKAGE_NAME}.gradle.LogSenderPlugin"
      displayName = "AndroidIDE LogSender Gradle Plugin"
      description = "Gradle plugin for applying LogSender-specific configuration to projects that are built with AndroidIDE"
      tags.set(setOf("androidide", "logsender"))
    }
  }
}

tasks.named<Jar>("jar") {
  archiveBaseName.set("androidide-gradle-plugin")
  archiveClassifier.set("") // Removes the default "all" classifier
  archiveVersion.set("")
}

// The jar the IDE puts on the init script's classpath. The init script finds it as a file, so there is no
// POM to bring this module's dependencies: the other modules' classes have to be inside. Gradle has Kotlin's.
val bundledJar = tasks.register<Jar>("bundledJar") {
  archiveBaseName.set("androidide-gradle-plugin")
  archiveClassifier.set("")
  archiveVersion.set("")
  destinationDirectory.set(layout.buildDirectory.dir("libs/bundled"))
  duplicatesStrategy = DuplicatesStrategy.EXCLUDE
  isPreserveFileTimestamps = false
  isReproducibleFileOrder = true

  from(sourceSets.main.map { it.output })
  val modules = configurations.runtimeClasspath.get().incoming.artifactView {
    componentFilter { it is ProjectComponentIdentifier }
  }
  from(modules.files.elements.map { jars -> jars.map { zipTree(it) } })
}

tasks.named<Test>("test") {
  val plugin = bundledJar.flatMap { it.archiveFile }
  inputs.file(plugin).withPathSensitivity(PathSensitivity.NONE)
  systemProperty("androidide.gradleInstallation", checkNotNull(gradle.gradleHomeDir).path)
  doFirst { systemProperty("androidide.bundledPlugin", plugin.get().asFile.path) }
}
