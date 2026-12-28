package dev.mutwakil.androidide.tooling.api;

/** Configuration of the download of library sources. */
public final class LibrarySourcesConfig {

  /**
   * Property that makes a build download the sources of the libraries in the project, or the Javadoc
   * of those without sources. The IDE sets it to <code>true</code> when it syncs a project.
   */
  public static final String PROPERTY_DOWNLOAD_SOURCES = "androidide.librarySources.download";

  private LibrarySourcesConfig() {
    throw new UnsupportedOperationException("This class cannot be instantiated.");
  }
}
