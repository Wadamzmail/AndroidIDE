package dev.mutwakil.androidide.tooling.api;

/**
 * A tooling model whose building downloads the sources of a project's libraries into Gradle's cache, if
 * {@link LibrarySourcesConfig#PROPERTY_DOWNLOAD_SOURCES} is set.
 */
public interface LibrarySourcesModel {

  /** How many libraries were looked up. */
  int getLibraryCount();
}
