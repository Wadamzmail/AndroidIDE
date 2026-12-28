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

package dev.mutwakil.androidide.lsp.java.providers;

import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import dev.mutwakil.androidide.lsp.api.IServerSettings;
import dev.mutwakil.androidide.lsp.java.compiler.JavaCompilerService;
import dev.mutwakil.androidide.lsp.java.compiler.SynchronizedTask;
import dev.mutwakil.androidide.lsp.java.providers.definition.ErroneousDefinitionProvider;
import dev.mutwakil.androidide.lsp.java.providers.definition.IJavaDefinitionProvider;
import dev.mutwakil.androidide.lsp.java.providers.definition.JavaDeclarations;
import dev.mutwakil.androidide.lsp.java.providers.definition.KotlinDefinition;
import dev.mutwakil.androidide.lsp.java.providers.definition.LocalDefinitionProvider;
import dev.mutwakil.androidide.lsp.java.providers.definition.RemoteDefinitionProvider;
import dev.mutwakil.androidide.lsp.java.utils.NavigationHelper;
import dev.mutwakil.androidide.lsp.models.DefinitionParams;
import dev.mutwakil.androidide.lsp.models.DefinitionResult;
import dev.mutwakil.androidide.models.Location;
import dev.mutwakil.androidide.models.Position;
import dev.mutwakil.androidide.progress.ICancelChecker;
import dev.mutwakil.androidide.projects.api.ModuleProject;
import dev.mutwakil.androidide.utils.DocumentUtils;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import jdkx.lang.model.element.Element;
import jdkx.lang.model.element.TypeElement;
import jdkx.lang.model.type.TypeKind;
import jdkx.tools.JavaFileObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DefinitionProvider extends CancelableServiceProvider {

  public static final List<Location> NOT_SUPPORTED = Collections.emptyList();
  private static final Logger LOG = LoggerFactory.getLogger(DefinitionProvider.class);
  private final JavaCompilerService compiler;
  private final IServerSettings settings;
  private Path file;
  private Position position;
  private int line, column;
  private KotlinDefinition kotlinDefinition;

  public DefinitionProvider(JavaCompilerService compiler, IServerSettings settings,
      ICancelChecker cancelChecker) {
    super(cancelChecker);
    this.compiler = compiler;
    this.settings = settings;
  }

  @NonNull
  public DefinitionResult findDefinition(@NonNull DefinitionParams params) {
    this.file = params.getFile();

    // 1-based line and column index
    this.line = params.getPosition().getLine() + 1;
    this.column = params.getPosition().getColumn() + 1;
    this.position = new Position(this.line, this.column);
    final List<Location> locations = findDefinition();

    LOG.debug("Found {} definitions...", locations.size());
    return new DefinitionResult(locations);
  }

  /**
   * What the last request pointed at, when that is declared in Kotlin. The result is empty then,
   * because javac only knows the generated stub, and opening it would invite edits that get lost.
   */
  @Nullable
  public KotlinDefinition getKotlinDefinition() {
    return kotlinDefinition;
  }

  public List<Location> findDefinition() {
    abortIfCancelled();
    final SynchronizedTask compile = compiler.compile(file);
    abortIfCancelled();
    final Element element =
        compile.get(task -> NavigationHelper.findElement(task, file, line, column, this));

    if (element == null) {
      LOG.error("Cannot find element at line: {} and column: {}", line, column);
      return NOT_SUPPORTED;
    }

    IJavaDefinitionProvider provider = null;
    final boolean isLocal = NavigationHelper.isLocal(element);
    if (!isLocal) {
      final Path stub = kotlinStubOf(element);
      if (stub != null) {
        kotlinDefinition = new KotlinDefinition(stub, JavaDeclarations.describe(element));
        return NOT_SUPPORTED;
      }
    }

    if (element.asType().getKind() == TypeKind.ERROR) {
      provider = new ErroneousDefinitionProvider(position, file, compiler, settings, this);
    } else if (isLocal) {
      provider = new LocalDefinitionProvider(position, file, compiler, settings, this);
    }

    if (provider == null) {
      final String className = className(element);
      if (TextUtils.isEmpty(className)) {
        LOG.error("No class name found for element: {}", element);
        return NOT_SUPPORTED;
      }

      final Optional<JavaFileObject> optional = compiler.findAnywhere(className);
      if (!optional.isPresent()) {
        LOG.error("Cannot find source file for class: {}", className);
        return NOT_SUPPORTED;
      }

      final JavaFileObject jfo = optional.get();
      if (DocumentUtils.isSameFile(Paths.get(jfo.toUri()), file)) {
        provider = new LocalDefinitionProvider(position, file, compiler, settings, this);
      } else {
        provider =
            new RemoteDefinitionProvider(position, file, compiler, settings, this).setOtherFile(jfo);
      }
    }

    return provider.findDefinition(element);
  }

  /** The stub that declares {@code element}, or null when it is not declared in Kotlin. */
  @Nullable
  private Path kotlinStubOf(Element element) {
    // A stub is found by the name of its top-level class only.
    TypeElement outermost = null;
    for (Element e = element; e != null; e = e.getEnclosingElement()) {
      if (e instanceof TypeElement) {
        outermost = (TypeElement) e;
      }
    }
    if (outermost == null || outermost.getQualifiedName().length() == 0) {
      return null;
    }
    return compiler
        .findAnywhere(outermost.getQualifiedName().toString())
        .map(file -> Paths.get(file.toUri()))
        .filter(ModuleProject::isJavaStub)
        .orElse(null);
  }

  private String className(Element element) {
    while (element != null) {
      abortIfCancelled();
      if (element instanceof TypeElement) {
        TypeElement type = (TypeElement) element;
        return type.getQualifiedName().toString();
      }
      element = element.getEnclosingElement();
    }
    return "";
  }
}
