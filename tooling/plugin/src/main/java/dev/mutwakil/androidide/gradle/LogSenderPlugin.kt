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

package dev.mutwakil.androidide.gradle

import com.android.build.api.component.analytics.AnalyticsEnabledApplicationVariant
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.variant.impl.ApplicationVariantImpl
import dev.mutwakil.androidide.buildinfo.BuildInfo
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.logging.Logging
import org.gradle.util.GradleVersion

/**
 * Plugin to manage LogSender in Android applications.
 *
 * @author Akash Yadav
 */
class LogSenderPlugin : Plugin<Project> {

  companion object {

    private const val LOGSENDER_DEPENDENCY_ARTIFACT = "logsender"

    private const val LOGSENDER_GROUP = "${BuildInfo.MVN_GROUP_ID}.$LIB_GROUP_LOGGING"

    internal const val LOGSENDER_NAMESPACE = "${BuildInfo.PACKAGE_NAME}.logsender"

    private val PROJECT_DEPENDENCY_PATH_SINCE = GradleVersion.version("8.11")

    private val logger = Logging.getLogger(LogSenderPlugin::class.java)
  }

  override fun apply(target: Project) {
    if (target.isTestEnv) {
      logger.lifecycle("Applying ${javaClass.simpleName} to project '${target.path}'")
    }

    target.run {

      check(plugins.hasPlugin(APP_PLUGIN)) {
        "${javaClass.simpleName} can only be applied to Android application projects."
      }

      (extensions.getByName(
        "androidComponents") as ApplicationAndroidComponentsExtension).apply {

        // Read from the build type DSL: AGP_VERSION_MINIMUM has no variant.debuggable, and
        // variantBuilder.debuggable is gone from AGP 9's public API, though 9.3.1 still answers it.
        // This misses a debuggable override that another plugin sets in beforeVariants.
        val debuggableBuildTypes = hashSetOf<String>()

        finalizeDsl { extension ->
          extension.buildTypes
            .filter { it.isDebuggable }
            .mapTo(debuggableBuildTypes) { it.name }

          if (debuggableBuildTypes.isEmpty()) {
            logger.warn("No debuggable build types found in project '${project.path}'")
          }
        }

        onVariants { variant ->
          if (variant.buildType in debuggableBuildTypes) {
            variant.withRuntimeConfiguration {

              val logsenderDependency = project.dependencies.ideDependency(
                LIB_GROUP_LOGGING,
                LOGSENDER_DEPENDENCY_ARTIFACT,
                project.isTestEnv
              )

              if (logsenderDependency is ExternalModuleDependency) {
                // a new snapshot is published for each build
                // therefore, we could mark this dependency as not changing
                // so that Gradle does not try to download this dependency on each build
                logger.debug("Marking logsender dependency as not-changing")
                logsenderDependency.isChanging = false
              }

              logger.lifecycle(
                "Adding LogSender dependency (version '${logsenderDependency.version}')" +
                    " to variant '${variant.name}' of project '${project.path}'"
              )

              logger.debug("Adding logsender dependency: $logsenderDependency")
              dependencies.add(logsenderDependency)

              useLogSenderProjectIfDeclared(project)
            }
          }
        }
      }
    }
  }

  /**
   * An app that already depends on a LogSender project, as AndroidIDE itself does, gets that
   * project instead of the published artifact. A second library with the same namespace fails the
   * manifest merge under AGP 9's android.uniquePackageNames=true default.
   *
   * Decided while resolving, not here: a LogSender project configured after the app has not set
   * its namespace yet.
   */
  private fun Configuration.useLogSenderProjectIfDeclared(project: Project) {
    val logSenderProject by lazy(LazyThreadSafetyMode.NONE) { declaredLogSenderProject(project) }

    val substitutions = resolutionStrategy.dependencySubstitution
    substitutions.all(Action { substitution ->
      val module = substitution.requested as? ModuleComponentSelector ?: return@Action
      if (module.group != LOGSENDER_GROUP || module.module != LOGSENDER_DEPENDENCY_ARTIFACT) {
        return@Action
      }

      logSenderProject?.let { path ->
        logger.lifecycle(
          "Using '$path' for LogSender in project '${project.path}': already a project dependency")
        substitution.useTarget(substitutions.project(path))
      }
    })
  }

  private fun Configuration.declaredLogSenderProject(project: Project): String? =
    allDependencies.withType(ProjectDependency::class.java)
      .map { it.projectPath() }
      .firstOrNull { path ->
        project.project(path).extensions.findByType(LibraryExtension::class.java)
          ?.namespace == LOGSENDER_NAMESPACE
      }

  // getPath() arrived in Gradle 8.11 and getDependencyProject() was removed in 9.0, but user
  // projects still run Gradle versions older than 8.11.
  private fun ProjectDependency.projectPath(): String =
    if (GradleVersion.current().baseVersion >= PROJECT_DEPENDENCY_PATH_SINCE) {
      path
    } else {
      (ProjectDependency::class.java.getMethod("getDependencyProject").invoke(this) as Project).path
    }

  private fun ApplicationVariant.withRuntimeConfiguration(
    action: Configuration.() -> Unit
  ) {
    if (this is ApplicationVariantImpl) {
      variantDependencies.runtimeClasspath.action()
    } else if (this is AnalyticsEnabledApplicationVariant) {
      delegate.withRuntimeConfiguration(action)
    }
  }
}
