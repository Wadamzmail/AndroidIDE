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

package dev.mutwakil.androidide.lsp.java.compiler;

import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.MAX_SOURCE_VERSION;
import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.PROP_ANDROIDIDE_JAVA_HOME;
import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.disableModules;
import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.enableModules;
import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.setLatestSourceVersion;
import static dev.mutwakil.androidide.javac.config.JavacConfigProvider.setLatestSupportedSourceVersion;
import static dev.mutwakil.androidide.utils.Environment.JAVA_HOME;

import androidx.annotation.NonNull;
import androidx.core.util.Pair;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import dev.mutwakil.androidide.app.BaseApplication;
import dev.mutwakil.androidide.javac.services.NBParserFactory;
import dev.mutwakil.androidide.javac.services.compiler.ReusableBorrow;
import dev.mutwakil.androidide.javac.services.partial.DiagnosticListenerImpl;
import dev.mutwakil.androidide.javac.services.util.JavaDiagnosticUtils;
import dev.mutwakil.androidide.lsp.java.models.CompilationRequest;
import dev.mutwakil.androidide.lsp.java.models.DiagnosticCode;
import dev.mutwakil.androidide.lsp.java.visitors.MethodRangeScanner;
import dev.mutwakil.androidide.models.Range;
import dev.mutwakil.androidide.preferences.internal.JavaPreferences;
import dev.mutwakil.androidide.projects.api.ModuleProject;
import dev.mutwakil.androidide.projects.util.StringSearch;
import dev.mutwakil.androidide.utils.ClassTrie;
import dev.mutwakil.androidide.utils.SourceClassTrie;
import dev.mutwakil.androidide.utils.StopWatch;
import jdkx.lang.model.SourceVersion;
import jdkx.tools.Diagnostic;
import jdkx.tools.JavaFileObject;
import openjdk.source.tree.CompilationUnitTree;
import openjdk.source.util.TreePath;
import openjdk.tools.javac.api.ClientCodeWrapper;
import openjdk.tools.javac.api.JavacTaskImpl;
import openjdk.tools.javac.code.Kinds;
import openjdk.tools.javac.tree.JCTree;
import openjdk.tools.javac.util.JCDiagnostic;

public class CompileBatch implements AutoCloseable {

    public static final String DEFAULT_COMPILER_SOURCE_AND_TARGET_VERSION = "11";
    static final String[] ANALYSIS_FLAGS = {
            "-proc:none",
            "-g",
            "-parameters",
            "-XDcompilePolicy=byfile",
            "-XD-Xprefer=source",
            "-XDide",
            "-XDkeepCommentsOverride=ignore",
            "-XDsuppressAbortOnBadClassFile",
            "-XDshould-stop.at=GENERATE",
            "-XDdiags.formatterOptions=-source",
            "-XDdiags.layout=%L%m|%L%m|%L%m",
            "-XDbreakDocCommentParsingOnError=false",
            "-Xlint:cast",
            "-Xlint:deprecation",
            "-Xlint:empty",
            "-Xlint:fallthrough",
            "-Xlint:finally",
            "-Xlint:path",
            "-Xlint:unchecked",
            "-Xlint:varargs",
            "-Xlint:static"
    };
    protected final JavaCompilerService parent;
    protected final ReusableBorrow borrow;
    protected final JavacTaskImpl task;
    protected final List<CompilationUnitTree> roots;
    protected final Map<String, List<Pair<Range, TreePath>>> methodPositions = new HashMap<>();
    protected DiagnosticListenerImpl diagnosticListener;
    /**
     * Indicates the task that requested the compilation is finished with it.
     */
    boolean closed;

    CompileBatch(
            JavaCompilerService parent,
            Collection<? extends JavaFileObject> files,
            CompilationRequest compilationRequest) {
        this.parent = parent;
        this.borrow = batchTask(parent, files);
        this.task = borrow.task;
        this.roots = new ArrayList<>();

        final var context = task.getContext();
        final var config = JavaCompilerConfig.instance(context);
        config.setFiles(files);

        if (compilationRequest.configureContext != null) {
            compilationRequest.configureContext.accept(context);
        }

        Objects.requireNonNull(compilationRequest, "A task processor is required");

        try {
            compilationRequest.compilationTaskProcessor.process(borrow.task, this::processCompilationUnit);
        } catch (Throwable e) {
            //borrow.close();
            throw new RuntimeException(e);
        }

        config.setFiles(null);
    }

    private void processCompilationUnit(final CompilationUnitTree root) {
        roots.add(root);
//    updatePositions(root, false);
    }

    void updatePositions(CompilationUnitTree tree, boolean allowDuplicate) {
        final StopWatch watch = new StopWatch("Scan method positions");
        final List<Pair<Range, TreePath>> positions = new ArrayList<>();
        new MethodRangeScanner(this.task).scan(tree, positions);
        final String path = new File(tree.getSourceFile().toUri()).getAbsolutePath();
        final List<Pair<Range, TreePath>> old = this.methodPositions.put(path, positions);
        if (old != null && !allowDuplicate) {
            throw new IllegalStateException(
                    "Duplicate CompilationUnitTree for file:" + tree.getSourceFile().toUri());
        }

        watch.log();
    }

    private ReusableBorrow batchTask(
            @NonNull JavaCompilerService parent, @NonNull Collection<? extends JavaFileObject> sources) {

        parent.diagnostics.clear();
        final Iterable<String> options = options();

        diagnosticListener =
                new DiagnosticListenerWrapper(parent.diagnostics::add, sources.iterator().next());

        final ReusableBorrow borrow =
                parent.compiler.getTask(
                        parent.fileManager, diagnosticListener, options, Collections.emptyList(), sources);

        if (parent.fileManager != null) {
            parent.fileManager.setContext(borrow.task.getContext());
        }

        return borrow;
    }

    @NonNull
    private List<String> options() {
        List<String> options = new ArrayList<>();

        // This won't be used if the current module is Android module project
        System.setProperty(PROP_ANDROIDIDE_JAVA_HOME, JAVA_HOME.getAbsolutePath());
        if (this.parent.module != null && this.parent.module.hasAndroidProject()) {
            setLatestSourceVersion(SourceVersion.RELEASE_8);
            setLatestSupportedSourceVersion(SourceVersion.RELEASE_11);
            disableModules();
        } else {
            setLatestSourceVersion(SourceVersion.RELEASE_11);
            setLatestSupportedSourceVersion(SourceVersion.RELEASE_11);
            enableModules();
        }

        setupCompileOptions(parent.module, options);
        //expermintal
        if (BaseApplication.getBaseInstance().getPrefManager().getBoolean(JavaPreferences.JAVA_PREVIEW_FEATURES_ENABLED, false))
            Collections.addAll(options, "--enable-preview");

        Collections.addAll(options, ANALYSIS_FLAGS);

        return options;
    }

    protected void setupCompileOptions(final ModuleProject module, final List<String> options) {
        if (module == null) {
            Collections.addAll(
                    options,
                    "-source",
                    DEFAULT_COMPILER_SOURCE_AND_TARGET_VERSION,
                    "-target",
                    DEFAULT_COMPILER_SOURCE_AND_TARGET_VERSION);
            return;
        }

        final var compilerSettings = module.getCompilerSettings();
        options.add("-source");
        options.add(Double.parseDouble(compilerSettings.getSourceCompatibility()) > MAX_SOURCE_VERSION ? String.valueOf(MAX_SOURCE_VERSION) : compilerSettings.getSourceCompatibility());
        options.add("-target");
        options.add(Double.parseDouble(compilerSettings.getTargetCompatibility()) > MAX_SOURCE_VERSION ? String.valueOf(MAX_SOURCE_VERSION) : compilerSettings.getTargetCompatibility());
    }

    @Override
    public void close() {
        closed = true;
    }

    /**
     * If the compilation failed because javac didn't find some package-private files in source files
     * with different names, list those source files.
     */
    Set<Path> needsAdditionalSources() {

        if (parent.getModule() == null) {
            return Collections.emptySet();
        }

        // Check for "class not found errors" that refer to package private classes
        Set<Path> addFiles = new HashSet<>();
        for (Diagnostic<? extends JavaFileObject> err : parent.diagnostics) {
            if (!DiagnosticCode.NOT_IMPORTED.getId().equals(err.getCode())) {
                continue;
            }
            if (!isValidFileRange(err)) {
                continue;
            }
            String packageName = packageName(err);
            ClassTrie.Node node = parent.getSourceClasses().findNode(packageName);
            if (node != null && node.isClass() && node instanceof SourceClassTrie.SourceNode) {
                addFiles.add(((SourceClassTrie.SourceNode) node).getFile());
            }
        }
        return addFiles;
    }

    private String packageName(Diagnostic<? extends JavaFileObject> err) {
        if (err instanceof ClientCodeWrapper.DiagnosticSourceUnwrapper) {
            JCDiagnostic diagnostic = ((ClientCodeWrapper.DiagnosticSourceUnwrapper) err).d;
            JCDiagnostic.DiagnosticPosition pos = diagnostic.getDiagnosticPosition();
            Object[] args = diagnostic.getArgs();
            Kinds.KindName kind = (Kinds.KindName) args[0];
            if (kind == Kinds.KindName.CLASS) {
                if (pos.toString().contains(".")) {
                    return pos.toString().substring(0, pos.toString().lastIndexOf('.'));
                }
            }
        }
        Path file = Paths.get(err.getSource().toUri());
        return StringSearch.packageName(file);
    }

    private boolean isValidFileRange(Diagnostic<? extends JavaFileObject> d) {
        return d.getSource().toUri().getScheme().equals("file")
                && d.getStartPosition() >= 0
                && d.getEndPosition() >= 0;
    }

    public static class DiagnosticListenerWrapper extends DiagnosticListenerImpl {

        private final Consumer<Diagnostic<? extends JavaFileObject>> consumer;

        public DiagnosticListenerWrapper(
                final Consumer<Diagnostic<? extends JavaFileObject>> consumer, JavaFileObject jfo) {
            super(jfo);
            this.consumer = consumer;
        }

        @Override
        public void report(final Diagnostic<? extends JavaFileObject> diagnostic) {
            if (isUnresolvedNameWithoutRange(diagnostic) && !restoreNameEnd(diagnostic)) {
                return;
            }
            consumer.accept(diagnostic);
            super.report(diagnostic);
        }

        /**
         * Whether this is an unresolved name whose range is not valid. In a lambda that is still being typed, as in
         * {@code call(x -> { new Foo}, javac reports the name from a copy of the tree. The copy has no entry in the
         * end position table, so its end position is -1.
         */
        private static boolean isUnresolvedNameWithoutRange(
                final Diagnostic<? extends JavaFileObject> diagnostic) {
            return DiagnosticCode.NOT_IMPORTED.getId().equals(diagnostic.getCode())
                    && (diagnostic.getStartPosition() < 0
                    || diagnostic.getEndPosition() < diagnostic.getStartPosition());
        }

        /** Gives a diagnostic's identifier its end position back. Returns false if its range is still not valid. */
        private static boolean restoreNameEnd(final Diagnostic<? extends JavaFileObject> diagnostic) {
            final JCDiagnostic javacDiagnostic = JavaDiagnosticUtils.asJCDiagnostic(diagnostic);
            if (javacDiagnostic == null
                    || !(javacDiagnostic.getTree() instanceof JCTree.JCIdent)
                    || !(javacDiagnostic.getDiagnosticSource().getEndPosTable()
                    instanceof NBParserFactory.NBJavacParser.EndPosTableImpl)) {
                return false;
            }
            final JCTree.JCIdent name = (JCTree.JCIdent) javacDiagnostic.getTree();
            ((NBParserFactory.NBJavacParser.EndPosTableImpl) javacDiagnostic.getDiagnosticSource().getEndPosTable())
                    .storeExactEnd(name, endOfName(diagnostic, name));
            return !isUnresolvedNameWithoutRange(diagnostic);
        }

        /** The end of {@code name} in the source, where a Unicode escape takes more than one character. */
        private static int endOfName(
                final Diagnostic<? extends JavaFileObject> diagnostic, final JCTree.JCIdent name) {
            final String text = name.name.toString();
            final int plainEnd = name.pos + text.length();
            final CharSequence source;
            try {
                source = diagnostic.getSource().getCharContent(true);
            } catch (IOException e) {
                return plainEnd;
            }

            int end = name.pos;
            for (int i = 0; i < text.length(); i++) {
                if (end >= source.length()) {
                    return plainEnd;
                }
                if (source.charAt(end) == text.charAt(i)) {
                    end++;
                    continue;
                }
                // An escape is a backslash, any number of u, and four hex digits.
                int digits = end + 1;
                while (digits < source.length() && source.charAt(digits) == 'u') {
                    digits++;
                }
                if (source.charAt(end) != '\\' || digits == end + 1 || digits + 4 > source.length()) {
                    // Edited since it was compiled.
                    return plainEnd;
                }
                end = digits + 4;
            }
            return end;
        }
    }
}
