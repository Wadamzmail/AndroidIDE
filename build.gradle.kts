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

import com.diffplug.spotless.LineEnding
import com.diffplug.spotless.extra.wtp.EclipseWtpFormatterStep
import dev.mutwakil.androidide.build.config.BuildConfig
import dev.mutwakil.androidide.build.config.FDroidConfig
import dev.mutwakil.androidide.build.config.MVN_GROUP_ID
import dev.mutwakil.androidide.build.config.publishingVersion
import dev.mutwakil.androidide.plugins.AndroidIDEPlugin
import dev.mutwakil.androidide.plugins.conf.configureAndroidModule
import dev.mutwakil.androidide.plugins.conf.configureJavaModule
import dev.mutwakil.androidide.plugins.conf.configureMavenPublish
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
	id("build-logic.root-project")
	alias(libs.plugins.android.application) apply false
	alias(libs.plugins.android.library) apply false
	alias(libs.plugins.kotlin.jvm) apply false
	alias(libs.plugins.kotlin.kapt) apply false
	alias(libs.plugins.kotlin.parcelize) apply false
	alias(libs.plugins.androidx.navigation.safeargs) apply false
	alias(libs.plugins.android.legacy.kapt) apply false
	alias(libs.plugins.maven.publish) apply false
	alias(libs.plugins.gradle.publish) apply false
	alias(libs.plugins.protobuf) apply false
	alias(libs.plugins.benchmark) apply false
	alias(libs.plugins.spotless)
}

// Root project has 'dev.mutwakil.androidide' as the group ID
project.group = MVN_GROUP_ID

subprojects {
	if (project != rootProject) {
		var group = project.parent!!.group
		if (project.parent != rootProject) {
			group = "$group.${project.parent!!.name}"
		}
		project.group = group
	}

	// Always load the F-Droid config
	FDroidConfig.load(project)

	afterEvaluate {
		apply { plugin(AndroidIDEPlugin::class.java) }
	}

	project.version = rootProject.version

	plugins.withId("com.android.application") {
		configureAndroidModule(libs.androidx.libDesugaring)
	}
	plugins.withId("com.android.library") {
		configureAndroidModule(libs.androidx.libDesugaring)
	}
	plugins.withId("java-library") { configureJavaModule() }
	plugins.withId("com.vanniktech.maven.publish.base") { configureMavenPublish() }

	plugins.withId("com.gradle.plugin-publish") {
		configure<GradlePluginDevelopmentExtension> {
			version = project.publishingVersion
		}
	}

	tasks.withType<KotlinCompile>().configureEach {
		compilerOptions.jvmTarget.set(JvmTarget.fromTarget(BuildConfig.JAVA_VERSION.majorVersion))
	}
}

spotless {
	ratchetFrom = "origin/dev"

	// Common directories to exclude
	// These mainly contain module that are external and huge, but are built from source
	val commonTargetExcludes =
		arrayOf(
			"composite-builds/build-deps/java-compiler/**/*",
			"composite-builds/build-deps/jaxp/**/*",
			"composite-builds/build-deps/jdk-compiler/**/*",
			"composite-builds/build-deps/jdk-jdeps/**/*",
			"composite-builds/build-deps/jdt/**/*",
			"composite-builds/build-logic/properties-parser/**/*",
			"event/eventbus/**/*",
			"subprojects/layout-editor/**/*",
			"xml/aaptcompiler/src/*/java/com/android/**/*",
			"tooling/builder-model-impl/src/*/java/com/android/**/*",
			"subprojects/flashbar/**/*",
			// Vendored Pebble 4.1.1, kept close to upstream.
			"subprojects/pebble/**/*",
			// Vendored from requery's release by vendor.sh, which checks it is unchanged (ADFA-7451)
			"subprojects/sqlite-android/upstream/**/*",
			"xml/dom/**/*",
			"termux/**/*",
		)

	// Dirs to PRUNE during the walk. Passing a fileTree to target() bypasses
	// Spotless's auto-prune of .git/.gradle/build, so restore them. flox is the
	// ADFA-4816 fix: its /nix/store symlinks (millions of files) made
	// spotlessCheck take 12+ minutes.
	// The pattern must match the directory node itself, because Gradle prunes a subtree only then;
	// `dir/**` matches the contents instead and forces a descend-and-filter. Bare names are
	// root-anchored: "flox" prunes only rootDir/flox, so anything that has to match at depth needs
	// the `**/` prefix the three entries below carry. Dropping it -- reading "**/.gradle" as
	// equivalent to ".gradle" -- would stop pruning every per-project cache dir and bring back the
	// ADFA-4816 12-minute spotlessCheck.
	val traversalExcludes =
		arrayOf(
			"flox",
			"**/.flox",
			"**/.git",
			"**/.gradle",
		)

	// Gradle build-output dirs (root + subprojects), relative to rootDir. Not
	// "**/build": source packages named `build` exist (e.g.
	// app/src/main/java/.../actions/build) and would be dropped.
	val buildOutputExcludes =
		allprojects
			.map {
				it.layout.buildDirectory
					.get()
					.asFile
					.relativeTo(rootDir)
					.invariantSeparatorsPath
			}.filter { it.isNotEmpty() && !it.startsWith("..") }
			.toTypedArray()

	// Target tree with the shared excludes applied; format-specific ones go in
	// extraExcludes.
	fun spotlessTarget(
		vararg includes: String,
		extraExcludes: Array<String> = emptyArray(),
	) = fileTree(rootDir) {
		include(*includes)
		exclude(*commonTargetExcludes)
		exclude(*traversalExcludes)
		exclude(*buildOutputExcludes)
		exclude(*extraExcludes)
	}

	// ALWAYS use line feeds (LF -- '\n')
	lineEndings = LineEnding.UNIX

	java {
		eclipse()
			.configFile("spotless.eclipse-java.xml")
			// Sort member variables in the following order
			//   SF,SI,SM,F,I,C,M,T = Static Fields, Static Initializers, Static Methods, Fields, Initializers, Constructors, Methods, (Nested) Types
			.sortMembersEnabled(true)
			.sortMembersOrder("SF,SI,SM,F,I,C,M,T")
			// Disable field sorting
			// some fields reference other fields of the same class, which can cause compilation
			// errors if re-ordered
			.sortMembersDoNotSortFields(true)
			// Sort members based on their visibility in the following order
			//   B,R,D,V = Public, Protected, Package, Private
			.sortMembersVisibilityOrderEnabled(true)
			.sortMembersVisibilityOrder("B,R,D,V")

		// use tabs
		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		// enable import ordering
		importOrder()

		removeUnusedImports()
		forbidWildcardImports()

		// Fix lambda formatting. Built-in replace() steps are equality-stable, so
		// spotlessJava stays cacheable/up-to-date; a custom FormatterFunc is not and
		// forces the Java format to re-run on every build.
		replace("Lambda fix paren", "} )", "})")
		replace("Lambda fix comma", "} ,", "},")

		target(spotlessTarget("**/src/*/java/**/*.java"))
	}

	kotlin {
		// compose-rules ruleset validates @Composable naming/conventions so we can enable
		// PascalCase Composables (see ktlint_function_naming_ignore_when_annotated_with in .editorconfig)
		val composeRulesKtlint =
			libs.compose.rules.ktlint
				.get()
		ktlint().customRuleSets(listOf("${composeRulesKtlint.module}:${composeRulesKtlint.version}"))
		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		target(
			spotlessTarget(
				"**/src/*/java/**/*.kt",
				"**/src/*/kotlin/**/*.kt",
			),
		)

		suppressLintsFor {
			// suppress the 'file name <some-file> should conform PascalCase' errors
			step = "ktlint"
			// shortCode = "standard:filename"
		}
	}

	kotlinGradle {
		ktlint()
		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		target(spotlessTarget("**/*.gradle.kts"))
	}

	format("xml") {
		eclipseWtp(EclipseWtpFormatterStep.XML)
			.configFile("spotless.eclipse-xml.prefs")

		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		// Eclipse WTP splits strings.xml entries across lines, so exclude it. LSP test
		// fixtures (testing/resources/test-project/**/*_template.xml) embed an
		// "@@cursor@@" marker inside attribute-like text; the formatter splits it
		// across lines too, breaking the marker lookup, so exclude those as well.
		target(
			spotlessTarget(
				"**/src/*/res/**/*.xml",
				extraExcludes =
					arrayOf(
						"**/src/*/res/values*/strings.xml",
						"testing/resources/test-project/**/*_template.xml",
					),
			),
		)
	}

	format("misc") {
		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		// Only .gitignore; `.gradle` is a cache dir, pruned via traversalExcludes.
		target(spotlessTarget("**/.gitignore"))
	}

	shell {
		leadingSpacesToTabs()
		trimTrailingWhitespace()
		endWithNewline()

		target(
			".githooks/**/*",
			"scripts/**/*",
		)
		// targetExclude("signing/androidide.keystore")
	}
}

tasks.named<Delete>("clean") {
	doLast {
		delete(rootProject.layout.buildDirectory)
	}
}
