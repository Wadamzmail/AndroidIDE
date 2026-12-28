package dev.mutwakil.androidide.gradle

import dev.mutwakil.androidide.tooling.api.LibrarySourcesConfig.PROPERTY_DOWNLOAD_SOURCES
import dev.mutwakil.androidide.tooling.api.LibrarySourcesModel
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.component.Artifact
import org.gradle.api.logging.Logging
import org.gradle.jvm.JvmLibrary
import org.gradle.language.base.artifact.SourcesArtifact
import org.gradle.language.java.artifact.JavadocArtifact
import org.gradle.tooling.provider.model.ToolingModelBuilder
import org.gradle.tooling.provider.model.ToolingModelBuilderRegistry
import java.io.Serializable
import javax.inject.Inject

/**
 * Provides [LibrarySourcesModel]. It is a model and not a task or a listener, since a sync runs no tasks,
 * and Gradle resolves a project's configurations only for who holds the project's lock.
 */
internal class LibrarySourcesPlugin @Inject constructor(
  private val registry: ToolingModelBuilderRegistry
) : Plugin<Project> {
  override fun apply(target: Project) = registry.register(LibrarySourcesModelBuilder())
}

/**
 * Downloads the sources of the libraries that the code of a project is compiled with into Gradle's cache,
 * where the IDE finds them. A library without sources gets its Javadoc instead, which nothing in the IDE reads yet.
 *
 * Nothing here may fail the sync: the sources are only a help to the reader.
 */
private class LibrarySourcesModelBuilder : ToolingModelBuilder {
  override fun canBuild(modelName: String): Boolean = modelName == LibrarySourcesModel::class.java.name

  override fun buildAll(modelName: String, project: Project): Any {
    val isEnabled = project.gradle.startParameter.projectProperties[PROPERTY_DOWNLOAD_SOURCES].toBoolean()
    return DefaultLibrarySourcesModel(if (isEnabled) download(project) else 0)
  }

  private fun download(project: Project): Int {
    try {
      val libraries = project.configurations
        .filter { it.isCanBeResolved && it.name.endsWith(COMPILE_CLASSPATH, ignoreCase = true) }
        .flatMapTo(linkedSetOf()) { librariesOf(it) }
      if (libraries.isEmpty()) return 0

      logger.lifecycle("Fetching the sources of ${libraries.size} libraries of project '${project.path}'")
      val withSources = project.fetch(libraries, SourcesArtifact::class.java)
      val others = libraries - withSources
      if (others.isNotEmpty()) project.fetch(others, JavadocArtifact::class.java)
      return libraries.size
    } catch (e: Exception) {
      logger.warn("Could not fetch the library sources of project '${project.path}': ${e.message}")
      logger.info("Could not fetch library sources", e)
      return 0
    }
  }

  /** The external libraries of [configuration]; none if it does not resolve, which is for the build to report. */
  private fun librariesOf(configuration: Configuration): List<ComponentIdentifier> =
    try {
      configuration.incoming.resolutionResult.allComponents
        .map { it.id }
        .filterIsInstance<ModuleComponentIdentifier>()
    } catch (e: Exception) {
      logger.info("Could not resolve '${configuration.name}' to fetch library sources", e)
      emptyList()
    }

  /** Downloads the artifacts of [type], and returns the libraries that have one. */
  private fun Project.fetch(
    libraries: Collection<ComponentIdentifier>,
    type: Class<out Artifact>
  ): Set<ComponentIdentifier> =
    dependencies.createArtifactResolutionQuery()
      .forComponents(libraries)
      .withArtifacts(JvmLibrary::class.java, type)
      .execute()
      .resolvedComponents
      .filter { component -> component.getArtifacts(type).any { it is ResolvedArtifactResult } }
      .mapTo(hashSetOf()) { it.id }

  private companion object {
    const val COMPILE_CLASSPATH = "compileClasspath"
    val logger = Logging.getLogger(LibrarySourcesPlugin::class.java)
  }
}

/** Gradle carries it to the IDE, which knows only the interface. */
private class DefaultLibrarySourcesModel(
  private val libraryCount: Int
) : LibrarySourcesModel, Serializable {
  override fun getLibraryCount(): Int = libraryCount
}
