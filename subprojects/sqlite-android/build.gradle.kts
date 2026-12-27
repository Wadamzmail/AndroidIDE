import dev.mutwakil.androidide.build.config.BuildConfig
import dev.mutwakil.androidide.plugins.NoDesugarPlugin

plugins {
	alias(libs.plugins.android.library)
}

apply {
	plugin(NoDesugarPlugin::class.java)
}

description = "requery's sqlite-android built on SQLite 3.54.1, for AndroidIDE-Dev and the apps it builds (ADFA-7451)"

private val upstream = "upstream/requery/sqlite-android"

android {
	// requery's own, so the classes and the AAR are what apps built with AndroidIDE-Dev already use
	namespace = "io.requery.android.sqlite"
	ndkVersion = BuildConfig.NDK_VERSION

	defaultConfig {
		// requery's minSdk: apps built with AndroidIDE-Dev use this AAR too
		minSdk = 21
		// One AAR for both ABIs of the phones AndroidIDE-Dev and the apps it builds run on: this module has no
		// v7/v8 flavors (AndroidModuleConf).
		ndk {
			abiFilters.clear()
			abiFilters += listOf("arm64-v8a", "armeabi-v7a")
		}
		externalNativeBuild {
			cmake {
				arguments += "-DANDROID_STL=none"
			}
		}
		// requery's keep rules: its JNI looks classes, fields and methods up by name
		consumerProguardFiles("$upstream/proguard-rules.pro")

		// The plain runner: BuildTest needs none of AndroidIDE-Dev's test setup, which AndroidModuleConf sets for
		// every module
		testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
		testInstrumentationRunnerArguments.clear()
	}

	sourceSets {
		getByName("main") {
			manifest.srcFile("$upstream/src/main/AndroidManifest.xml")
			java.srcDir("$upstream/src/main/java")
		}
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_1_8
		targetCompatibility = JavaVersion.VERSION_1_8
	}

	buildFeatures {
		viewBinding = false
		buildConfig = false
	}

	externalNativeBuild {
		cmake {
			path = file("src/main/cpp/CMakeLists.txt")
			version = "3.31.0+"
		}
	}
}

dependencies {
	api(libs.androidx.core)
	api(libs.androidx.sqlite.api)

	androidTestImplementation(libs.tests.androidx.junit)
	androidTestImplementation(libs.tests.androidx.test.core)
	androidTestImplementation(libs.tests.androidx.test.runner)
}

// The AAR the templates build against, published by release-sqlite-android.yml
tasks.register<Copy>("createSqliteAndroidAar") {
	dependsOn("assembleRelease")
	from(layout.buildDirectory.file("outputs/aar/sqlite-android-release.aar"))
	into(layout.buildDirectory.dir("libs"))
	rename { "sqlite-android.aar" }
}
