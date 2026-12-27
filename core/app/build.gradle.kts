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

@file:Suppress("UnstableApiUsage")

import dev.mutwakil.androidide.build.config.BuildConfig
import dev.mutwakil.androidide.desugaring.utils.JavaIOReplacements.applyJavaIOReplacements
import dev.mutwakil.androidide.plugins.AndroidIDEAssetsPlugin
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
	id("dev.mutwakil.androidide.core-app")
	alias(libs.plugins.android.application)
	alias(libs.plugins.android.legacy.kapt)
	alias(libs.plugins.kotlin.parcelize)
	alias(libs.plugins.androidx.navigation.safeargs)
	id("dev.mutwakil.androidide.desugaring")
	alias(libs.plugins.kotlin.compose)
}

apply {
	plugin(AndroidIDEAssetsPlugin::class.java)
}

buildscript {
	dependencies {
		classpath(libs.logging.logback.core)
		classpath(libs.composite.desugaringCore)
	}
}

android {
	namespace = BuildConfig.PACKAGE_NAME

	defaultConfig {
		applicationId = BuildConfig.PACKAGE_NAME
		vectorDrawables.useSupportLibrary = true
	}

	androidResources {
		generateLocaleConfig = true
	}

	buildFeatures {
		aidl = true
		dataBinding = true
		compose = true
	}

	buildTypes {
		release {
			isShrinkResources = true
			manifestPlaceholders["sentryDsn"] = ""
		}
		debug {
			manifestPlaceholders["sentryDsn"] = ""
		}
		create("profileable") {
			initWith(getByName("release"))
			isProfileable = true
			matchingFallbacks += "release"
			manifestPlaceholders["sentryDsn"] = ""
			// signingConfig = signingConfigs.getByName("debug")
		}
	}

	lint {
		abortOnError = false
		disable.addAll(arrayOf("VectorPath", "NestedWeights", "ContentDescription", "SmallSp"))
	}

	packaging {
		resources {
			excludes += "META-INF/DEPENDENCIES"
			excludes += "META-INF/gradle/incremental.annotation.processors"

			// Beider-Morse phonetic rule data (commons-codec); unused, no code calls the phonetic encoders.
			excludes += "org/apache/commons/codec/language/bm/**"
			// JLine console resources bundled in the Kotlin analysis-api jar; used headlessly, no REPL/console.
			excludes += "org/jetbrains/kotlin/org/jline/**"
			// IntelliJ plugin K2-mode compatibility manifest; meaningless outside a real IntelliJ session.
			excludes += "pluginsCompatibleWithK2Mode.txt"
			// Raw .proto sources: protobuf well-known types from protobuf jars, plus our own
			// project-models/aapt2-proto/profiler/jvm-symbol-models modules, which the protobuf
			// gradle plugin bundles into "resources" by default. Only protoc/codegen reads these
			// at build time; nothing imports them across module boundaries, so they don't belong
			// in the shipped APK.
			excludes += "**/*.proto"
			// protobuf edition feature-default descriptors, used by protoc/codegen, not the lite runtime.
			excludes += "**/java_features_proto-descriptor-set.proto.bin"
			// httpclient's public-suffix cookie-domain data; unused, no code touches Apache HttpClient directly.
			excludes += "mozilla/public-suffix-list.txt"
			// Apache httpclient/httpcore version metadata, used only to build a default User-Agent string.
			excludes += "org/apache/http/client/version.properties"
			excludes += "org/apache/http/version.properties"
			// Version metadata for transitive google-http-client/google-auth-library deps.
			excludes += "com/google/api/client/http/google-http-client.properties"
			excludes += "com/google/auth/oauth2/google-auth-library.properties"
			// Version metadata for the shaded OpenTelemetry API in the Kotlin compiler embeddable jar.
			excludes += "org/jetbrains/kotlin/io/opentelemetry/**/version.properties"
			// unbescape's own version metadata; unused at runtime.
			excludes += "org/unbescape/unbescape.properties"
			// Shaded log4j NOTICE from the Kotlin compiler embeddable jar.
			excludes += "org/jetbrains/kotlin/org/apache/log4j/NOTICE"
			// IntelliJ platform plugin descriptors for the frontback PSI module; meaningless outside a real IntelliJ session.
			excludes += "intellij.java.frontback.psi.xml"
			excludes += "intellij.java.frontback.psi.impl.xml"
			// jgit's OSGi bundle localization data; unused outside an OSGi runtime.
			excludes += "OSGI-INF/l10n/plugin.properties"
			// kotlinx-coroutines debug-agent resource; no DebugProbes.install() or java agent in this repo.
			excludes += "DebugProbesKt.bin"

			pickFirsts += "kotlin/internal/internal.kotlin_builtins"
			pickFirsts += "kotlin/reflect/reflect.kotlin_builtins"
			pickFirsts += "kotlin/kotlin.kotlin_builtins"
			pickFirsts += "kotlin/coroutines/coroutines.kotlin_builtins"
			pickFirsts += "kotlin/ranges/ranges.kotlin_builtins"
			pickFirsts += "kotlin/concurrent/atomics/atomics.kotlin_builtins"
			pickFirsts += "kotlin/collections/collections.kotlin_builtins"
			pickFirsts += "kotlin/annotation/annotation.kotlin_builtins"

			pickFirsts += "META-INF/FastDoubleParser-LICENSE"
			pickFirsts += "META-INF/thirdparty-LICENSE"
			pickFirsts += "META-INF/FastDoubleParser-NOTICE"
			pickFirsts += "META-INF/thirdparty-NOTICE"
		}

		jniLibs {
			// Compress the native libraries in the APK; the installer extracts them. AGP 9 rejects
			// android:extractNativeLibs="true" in the manifest, which did this before.
			useLegacyPackaging = true
		}
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_21
		targetCompatibility = JavaVersion.VERSION_21
		isCoreLibraryDesugaringEnabled = true
	}
}

kapt {
	arguments {
		arg("eventBusIndex", "${BuildConfig.PACKAGE_NAME}.events.AppEventsIndex")
	}
}

desugaring {
	replacements {
		includePackage(
			"org.eclipse.jgit",
		)

		applyJavaIOReplacements()
	}
}

configurations.configureEach {
	exclude(group = "org.jetbrains.kotlin", module = "kotlin-android-extensions-runtime")
}

dependencies {
	implementation(libs.androidx.room.ktx)
	debugImplementation(libs.common.leakcanary)

	// Annotation processors
	kapt(libs.common.glide.ap)
	kapt(libs.google.auto.service)
	kapt(projects.annotation.processors)
	kapt(libs.androidx.room.compiler)

	implementation(libs.common.editor)
	implementation(libs.common.utilcode)
	implementation(libs.common.glide)
	implementation(libs.common.jsoup)
	implementation(libs.common.kotlin.coroutines.android)
	implementation(libs.okhttp)
	implementation(libs.common.retrofit)
	implementation(libs.common.retrofit.gson)
	implementation(libs.common.charts)
	implementation(libs.common.hiddenApiBypass)
	implementation(libs.aapt2.common)

	implementation(libs.google.auto.service.annotations)
	implementation(libs.google.gson)
	implementation(libs.google.guava)

	implementation(libs.commons.text.v1140)

	// Git
	implementation(libs.git.jgit)

	// Compose (ADR 0009 - new IDE dialogs/screens are Compose)
	implementation(platform(libs.compose.bom))
	implementation(libs.compose.runtime)
	implementation(libs.compose.ui)
	implementation(libs.compose.foundation)
	implementation(libs.compose.material3)
	implementation(libs.compose.activity)
	implementation(libs.compose.lifecycle.runtime)
	implementation(projects.subprojects.commonCompose)
	implementation(libs.compose.ui.tooling.preview)
	implementation(libs.compose.material.icons.core)
	implementation(libs.compose.material.icons.extended)
	debugImplementation(libs.compose.ui.tooling)

	// AndroidX
	implementation(libs.androidx.splashscreen)
	implementation(libs.androidx.annotation)
	implementation(libs.androidx.appcompat)
	implementation(libs.androidx.cardview)
	implementation(libs.androidx.constraintlayout)
	implementation(libs.androidx.coordinatorlayout)
	implementation(libs.androidx.drawer)
	implementation(libs.androidx.grid)
	implementation(libs.androidx.nav.fragment)
	implementation(libs.androidx.nav.ui)
	implementation(libs.androidx.preference)
	implementation(libs.androidx.recyclerview)
	implementation(libs.androidx.transition)
	implementation(libs.androidx.vectors)
	implementation(libs.androidx.animated.vectors)
	implementation(libs.androidx.work)
	implementation(libs.androidx.work.ktx)
	implementation(libs.google.material)
	// Metrics carousel (ADFA-5487). Already on the classpath transitively; declared so the
	// compile-time use in MetricsCarouselAdapter does not depend on another library's graph.
	implementation(libs.androidx.viewpager2.v110beta02)
	implementation(libs.google.flexbox)
	implementation(libs.androidx.localbroadcastmanager)
	implementation(libs.androidx.legacy)

	// Kotlin
	implementation(libs.androidx.core.ktx)
	implementation(libs.common.kotlin)

	// Dependencies in composite build
	implementation(libs.composite.appintro)
	implementation(libs.composite.desugaringCore)
	implementation(libs.composite.javapoet)

	// Local projects here
	implementation(projects.core.actions)
	implementation(projects.core.common)
	implementation(projects.core.indexingApi)
	implementation(projects.core.indexingCore)
	implementation(projects.core.lspApi)
	implementation(projects.core.resources)
	implementation(projects.editor.impl)
	implementation(projects.editor.lexers)
	implementation(projects.event.eventbus)
	implementation(projects.event.eventbusAndroid)
	implementation(projects.event.eventbusEvents)
	implementation(projects.java.javacServices)
	implementation(projects.java.lsp)
	implementation(projects.logging.idestats)
	implementation(projects.logging.logsender)
	implementation(projects.termux.application)
	implementation(projects.termux.view)
	implementation(projects.termux.emulator)
	implementation(projects.termux.shared)
	implementation(projects.tooling.api)
	implementation(projects.tooling.pluginConfig)
	implementation(projects.utilities.buildInfo)
	implementation(projects.utilities.lookup)
	implementation(projects.utilities.preferences)
	implementation(projects.utilities.templatesApi)
	implementation(projects.utilities.templatesImpl)
	implementation(projects.utilities.treeview)
	implementation(projects.utilities.uidesigner)
	implementation(projects.utilities.xmlInflater)
	implementation(projects.xml.aaptcompiler)
	implementation(projects.xml.lsp)
	implementation(projects.xml.utils)
	implementation(projects.lsp.kotlin)
	implementation(projects.subprojects.kotlinAnalysisApi)
	implementation(projects.subprojects.composePreview)
	implementation(projects.subprojects.projects)
	implementation(projects.subprojects.projectModels)
	implementation(projects.subprojects.gitCore)
	implementation(projects.subprojects.layoutEditor)
	implementation(projects.subprojects.ideConfigurations)
	implementation(projects.subprojects.ideProvider)
	implementation(projects.subprojects.markdownPreviewer)
	implementation(projects.subprojects.floatingWindow)
	implementation(projects.pluginApi)
	implementation(projects.pluginManager)
	implementation(projects.lsp.external)

	implementation(libs.external.customizable.cardview)

	// This is to build the tooling-api-impl project before the app is built
	// So we always copy the latest JAR file to assets
	compileOnly(projects.tooling.impl)

	implementation(projects.logging.logsender)

	implementation(libs.libsu.core)

	// Sentry Android SDK (core + replay for quality configuration)
//  implementation(libs.sentry.core)
//  implementation(libs.sentry.android.core)

	implementation(platform(libs.koin.bom))
	implementation(libs.koin.android)

	testImplementation(projects.testing.unitTest)
	testImplementation(libs.tests.kotlinx.coroutines)
	androidTestImplementation(projects.testing.androidTest)
}

// The IDE's own project templates are plain files under src/templates, shipped as one .ait archive.
abstract class PackTemplatesTask : DefaultTask() {
	@get:InputDirectory
	@get:PathSensitive(PathSensitivity.RELATIVE)
	abstract val templates: DirectoryProperty

	@get:OutputDirectory
	abstract val assets: DirectoryProperty

	@TaskAction
	fun pack() {
		val root = templates.get().asFile
		val target = assets.get().asFile.resolve("templates/core.ait")
		target.parentFile.mkdirs()
		ZipOutputStream(target.outputStream().buffered()).use { zip ->
			root
				.walkTopDown()
				.filter { it.isFile }
				.map { it.relativeTo(root).invariantSeparatorsPath to it }
				.sortedBy { it.first }
				.forEach { (name, file) ->
					// a fixed time keeps the archive the same from one build to the next
					zip.putNextEntry(ZipEntry(name).apply { time = 0 })
					file.inputStream().use { it.copyTo(zip) }
					zip.closeEntry()
				}
		}
	}
}

val packTemplates =
	tasks.register<PackTemplatesTask>("packTemplates") {
		templates.set(layout.projectDirectory.dir("src/templates"))
	}

androidComponents {
	onVariants { variant ->
		variant.sources.assets?.addGeneratedSourceDirectory(packTemplates, PackTemplatesTask::assets)
	}
}
