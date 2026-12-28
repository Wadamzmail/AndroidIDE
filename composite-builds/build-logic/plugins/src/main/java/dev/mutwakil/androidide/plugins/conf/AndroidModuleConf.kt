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

package dev.mutwakil.androidide.plugins.conf

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.FilterConfiguration
import dev.mutwakil.androidide.build.config.BuildConfig
import dev.mutwakil.androidide.build.config.FDroidConfig
import dev.mutwakil.androidide.build.config.fullVersionName
import dev.mutwakil.androidide.build.config.isFDroidBuild
import dev.mutwakil.androidide.build.config.projectVersionCode
import dev.mutwakil.androidide.plugins.tasks.GenerateAppBuildConfigTask
import dev.mutwakil.androidide.plugins.util.SdkUtils.getAndroidJar
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.testing.Test

/**
 * ABIs for which the product flavors will be created.
 * The keys in this map are the names of the product flavors whereas,
 * the value for each flavor is a number that will be incremented to the base version code of the IDE
 * and set as the version code of that flavor.
 *
 * For example, if the base version code of the IDE is 270 (for v2.7.0), then for arm64-v8a
 * flavor, the version code will be `100 * 270 + 1` i.e. `27001`
 */
internal val flavorsAbis = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2)
private val disabledCoreLibDesugaringForModules = arrayOf(
  ":logging:logsender",
  ":logging:logger"
)

fun Project.configureAndroidModule(
  coreLibDesugDep: Provider<MinimalExternalModuleDependency>
) {
  val isAppModule = plugins.hasPlugin("com.android.application")
  assert(
    isAppModule || plugins.hasPlugin("com.android.library")
  ) {
    "${javaClass.simpleName} can only be applied to Android projects"
  }

  val androidJar = extensions.getByType(AndroidComponentsExtension::class.java)
    .getAndroidJar(assertExists = true)
  val frameworkStubsJar = findProject(":utilities:framework-stubs")!!.file("libs/android.jar")
    .also { it.parentFile.mkdirs() }

  // The size tells one SDK's JAR from another's, so a change of compileSdk replaces the old copy.
  if (!frameworkStubsJar.isFile || frameworkStubsJar.length() != androidJar.length()) {
    androidJar.copyTo(frameworkStubsJar, overwrite = true)
  }

  val android = extensions.getByType(CommonExtension::class.java)

  android.lint.checkDependencies = true
  android.lint.checkReleaseBuilds = false

  android.packaging.resources.apply {
    excludes.addAll(
      arrayOf(
        "META-INF/CHANGES",
        "META-INF/README.md",
      )
    )
    pickFirsts.addAll(
      arrayOf(
        "META-INF/eclipse.inf",
        "META-INF/LICENSE.md",
        "META-INF/AL2.0",
        "META-INF/LGPL2.1",
        "META-INF/INDEX.LIST",
        "about_files/LICENSE-2.0.txt",
        "plugin.xml",
        "plugin.properties",
        "about.mappings",
        "about.properties",
        "about.ini",
        "modeling32.png"
      )
    )
  }

  android.compileSdk = BuildConfig.COMPILE_SDK

  android.defaultConfig.apply {
    minSdk = BuildConfig.MIN_SDK
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  android.compileOptions.apply {
    sourceCompatibility = BuildConfig.JAVA_VERSION
    targetCompatibility = BuildConfig.JAVA_VERSION
  }

  when (android) {
    is ApplicationExtension -> configureApplicationDefaults(android)
    is LibraryExtension -> configureLibraryDefaults(android)
  }

  configureCoreLibDesugaring(android, coreLibDesugDep)
  packageKaptGeneratedResources()

  if (android is ApplicationExtension && plugins.hasPlugin("dev.mutwakil.androidide.core-app")) {
    configureCoreApp(android)
  } else {
    android.defaultConfig.ndk.abiFilters.apply {
      clear()
      addAll(flavorsAbis.keys)
    }
  }

  android.buildTypes.getByName("debug").isMinifyEnabled = false
  android.buildTypes.getByName("release").apply {
    // from AGP 8.4.0 onwards, there are some behavioral changes in R8
    // enabling R8 on library projects results in missing class errors
    // see https://issuetracker.google.com/issues/338411137#comment11
    isMinifyEnabled = isAppModule
    proguardFiles(android.getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
  }

  // development build type
  // similar to 'release', but disables proguard/r8
  // this build type can be used to gain release-like performance at runtime
  // the build are faster for this build type as compared to 'release'
  android.buildTypes.create("dev").apply {
    initWith(android.buildTypes.getByName("release"))
    isMinifyEnabled = false
  }

  android.testOptions.unitTests.isIncludeAndroidResources = true

  if (!project.file("src/test").isDirectory) {
    // Gradle 9 fails a test task that discovers no tests, and AGP creates one here regardless.
    tasks.withType(Test::class.java).configureEach { failOnNoDiscoveredTests.set(false) }
  }

  android.buildFeatures.viewBinding = true
  // core:app gets its own, without the version. See registerAppBuildConfig.
  android.buildFeatures.buildConfig = project.path != ":core:app"
}

private fun Project.configureApplicationDefaults(android: ApplicationExtension) {
  android.defaultConfig.apply {
    targetSdk = BuildConfig.TARGET_SDK
    versionCode = projectVersionCode
    versionName = fullVersionName

    // required
    multiDexEnabled = true
  }
}

private fun Project.configureLibraryDefaults(android: LibraryExtension) {
  android.defaultConfig.multiDexEnabled = true
  android.testOptions.targetSdk = BuildConfig.TARGET_SDK
  android.lint.targetSdk = BuildConfig.TARGET_SDK

  // AGP 9 fails on a missing consumer rules file; AGP 8 silently ignored it.
  if (project.file("consumer-rules.pro").isFile) {
    android.buildTypes.getByName("release").consumerProguardFiles("consumer-rules.pro")
  }
}

private fun Project.configureCoreApp(android: ApplicationExtension) {
  android.splits.abi.apply {
    reset()
    isEnable = true
    isUniversalApk = false
    if (isFDroidBuild) {
      include(FDroidConfig.fDroidBuildArch!!)
    } else {
      include(*flavorsAbis.keys.toTypedArray())
    }
  }

  extensions.getByType(ApplicationAndroidComponentsExtension::class.java).onVariants { variant ->
    variant.outputs.forEach { output ->
      // version code increment
      val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
      val verCodeIncr = flavorsAbis[abi]
        ?: throw UnsupportedOperationException("Universal APKs are not supported!")

      output.versionCode.set(100 * projectVersionCode + verCodeIncr)
    }
  }

  registerAppBuildConfig()
}

/**
 * Replaces AGP's BuildConfig in core:app with one that leaves out the version, so that a new commit
 * does not compile core:app again. AGP rejects `buildConfigField` while its own is off, so new
 * fields go in [GenerateAppBuildConfigTask].
 */
private fun Project.registerAppBuildConfig() {
  extensions.getByType(ApplicationAndroidComponentsExtension::class.java).onVariants { variant ->
    val task = tasks.register(
      "generate${variant.name.replaceFirstChar { it.uppercase() }}AppBuildConfig",
      GenerateAppBuildConfigTask::class.java
    ) {
      packageName.set(variant.namespace)
      debuggable.set(variant.debuggable)
      applicationId.set(variant.applicationId)
      buildTypeName.set(variant.buildType)
    }
    variant.sources.java?.addGeneratedSourceDirectory(task, GenerateAppBuildConfigTask::outputDir)
  }
}

private fun Project.configureCoreLibDesugaring(
  android: CommonExtension,
  coreLibDesugDep: Provider<MinimalExternalModuleDependency>
) {
  val coreLibDesugaringEnabled = project.path !in disabledCoreLibDesugaringForModules

  android.compileOptions.isCoreLibraryDesugaringEnabled = coreLibDesugaringEnabled

  if (coreLibDesugaringEnabled) {
    project.dependencies.add("coreLibraryDesugaring", coreLibDesugDep)
  }
}
