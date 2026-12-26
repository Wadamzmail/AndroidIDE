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


import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import dev.mutwakil.androidide.build.config.BuildConfig

plugins {
  alias(libs.plugins.kotlin.jvm)
}



dependencies {
  implementation(kotlin("stdlib"))

  implementation(projects.annotation.annotations)
  implementation(projects.event.eventbus)

  implementation(libs.androidx.annotation)
  implementation(libs.common.javapoet)

  implementation(libs.common.greenrobot.java.common)

  implementation(libs.google.auto.service.annotations)
  annotationProcessor(libs.google.auto.service)

  // Generates the required META-INF descriptor to make the processor incremental.
  compileOnly(libs.common.incap)
  annotationProcessor(libs.common.incap.processor)
}

tasks.withType<KotlinCompile> {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
  }
}