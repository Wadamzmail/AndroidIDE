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

import static java.util.Collections.emptyList;
import static java.util.Collections.emptySet;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import dev.mutwakil.androidide.javac.config.JavacConfigProvider;
import dev.mutwakil.androidide.javac.services.fs.AndroidFsProviderImpl;
import dev.mutwakil.androidide.javac.services.fs.JarPackageProviderImpl;
import dev.mutwakil.androidide.projects.api.AndroidModule;
import dev.mutwakil.androidide.projects.api.ModuleProject;
import dev.mutwakil.androidide.projects.models.AndroidProjectExtsKt;
import dev.mutwakil.androidide.projects.models.ArtifactScope;
import dev.mutwakil.androidide.projects.util.StringSearch;
import dev.mutwakil.androidide.utils.ClassTrie;
import dev.mutwakil.androidide.utils.Environment;
import dev.mutwakil.androidide.utils.SourceClassTrie;
import dev.mutwakil.androidide.zipfs2.JarPackageProvider;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import jdkx.tools.DiagnosticListener;
import jdkx.tools.FileObject;
import jdkx.tools.ForwardingJavaFileManager;
import jdkx.tools.JavaFileObject;
import jdkx.tools.StandardLocation;
import openjdk.tools.javac.file.CacheFSInfo;
import openjdk.tools.javac.file.JavacFileManager;
import openjdk.tools.javac.util.Context;
import openjdk.tools.javac.util.Log;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SourceFileManager extends ForwardingJavaFileManager<JavacFileManager> {

	public static final SourceFileManager NO_MODULE;
	private static final Logger LOG;
	// Keyed by scope as well as module: a shared entry would give main code the test classpath, or tests main's.
	private static final Map<Key, SourceFileManager> cachedFileManagers = new ConcurrentHashMap<>();
	// Done once every file manager clearCache has forgotten is closed. Guarded by the class.
	private static CompletableFuture<Void> pendingCloses = CompletableFuture.completedFuture(null);

	static {
		// Initialize LOG first to prevent NPE
		LOG = LoggerFactory.getLogger(SourceFileManager.class);
		NO_MODULE = new SourceFileManager(null, null);
	}

	public static void clearCache() {
		clearCache(() -> {
		});
	}

	/**
	 * Forgets and closes every cached file manager, then runs {@code whenClosed}. Never waits: a file manager that a compile is using is closed once that compile lets go of it, and {@code whenClosed} then runs on another thread. It also waits for the file managers that an earlier call could not close yet, since they may read from what {@code whenClosed} closes.
	 */
	public static void clearCache(@NonNull Runnable whenClosed) {
		final Map<SourceFileManager, CompletableFuture<Void>> closing = new LinkedHashMap<>();
		final CompletableFuture<Void> allClosed;
		synchronized (SourceFileManager.class) {
			for (final Key key : cachedFileManagers.keySet()) {
				final SourceFileManager fileManager = cachedFileManagers.remove(key);
				if (fileManager != null) {
					closing.put(fileManager, new CompletableFuture<>());
				}
			}
			final List<CompletableFuture<Void>> pending = new ArrayList<>(closing.values());
			pending.add(pendingCloses);
			allClosed = CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]));
			pendingCloses = allClosed;
		}

		closing.forEach((fileManager, closed) -> fileManager.closeOnceFree(() -> closed.complete(null)));
		allClosed.thenRun(whenClosed);
	}

	public static SourceFileManager forModule(@NonNull ModuleProject project) {
		return forModule(project, ArtifactScope.Main.INSTANCE);
	}

	/** The file manager for {@code project}'s {@code scope} sources. */
	public static SourceFileManager forModule(@NonNull ModuleProject project, @NonNull ArtifactScope scope) {
		Objects.requireNonNull(project);
		return cachedFileManagers.computeIfAbsent(new Key(project, scope), SourceFileManager::createForModule);
	}

	/* Mirrors JavacTool.getStandardFileManager, plus the shared jar package provider. It must be in the context before the file manager is built, because the classpath archive containers are created in the constructor and read the provider only once. */
	static JavacFileManager createDelegateFileManager() {
		final Context context = new Context();
		context.put(Locale.class, Locale.getDefault());
		context.put(DiagnosticListener.class, (DiagnosticListener<JavaFileObject>) msg -> LOG.debug(String.valueOf(msg)));
		context.put(Log.errKey, new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true));
		CacheFSInfo.preRegister(context);
		context.put(JarPackageProvider.class, JarPackageProviderImpl.INSTANCE);
		return new JavacFileManager(context, true, StandardCharsets.UTF_8);
	}

	/** Makes every cached file manager list the Kotlin stubs again. */
	public static void invalidateKotlinStubs() {
		cachedFileManagers.values().forEach(fileManager -> fileManager.kotlinStubs.invalidate());
	}

	private static SourceFileManager createForModule(@NonNull Key key) {
		LOG.info("Creating source file manager instance for module: {}, test scope: {}", key.module(), key.scope());
		return new SourceFileManager(key.module(), key.scope());
	}

	// The JavacFileManager behind this is not thread-safe, and every compiler for this module and scope shares it
	// (ADFA-7537). Each compiler's SynchronizedTask holds this lock, not its own, so their compiles take turns.
	private final ReentrantLock compileLock = new ReentrantLock();

	private volatile boolean closed;

	private final ModuleProject module;

	private final ArtifactScope scope;

	private final KotlinStubSourcePath kotlinStubs;

	private SourceFileManager(final ModuleProject module, final ArtifactScope scope) {
		super(createDelegateFileManager());
		this.module = module;
		this.scope = scope;
		this.kotlinStubs = module == null
				? KotlinStubSourcePath.EMPTY
				: new KotlinStubSourcePath(module.getCompileJavaStubsSourceDirs(scope).stream().map(File::toPath).collect(Collectors.toList()));

		AndroidFsProviderImpl.INSTANCE.init();

		if (module == null) {
			return;
		}

		// Must be set before setting classpaths
		System.setProperty(JavacConfigProvider.PROP_ANDROIDIDE_JAVA_HOME,
				Environment.JAVA_HOME.getAbsolutePath());

		final Set<File> sourcePath = module.getCompileSourceDirectories(scope);
		setLocationLogError(StandardLocation.SOURCE_PATH, sourcePath);
		setLocationLogError(StandardLocation.CLASS_PATH, configureClasspaths(module));
		listLocations(EnumSet.of(StandardLocation.CLASS_PATH, StandardLocation.PLATFORM_CLASS_PATH));
	}

	@Override
	public void close() throws IOException {
		super.close();
		closed = true;
	}

	/** The lock every compile against this file manager holds. Reentrant, so code already holding it may take it again. */
	public ReentrantLock compileLock() {
		return compileLock;
	}

	@Override
	public boolean contains(Location location, FileObject file) throws IOException {
		if (location == StandardLocation.SOURCE_PATH) {
			SourceFileObject source = (SourceFileObject) file;
			return kotlinStubs.classNameOf(source.path) != null || module.javaSourceClasses(scope).findSource(source.path) != null;
		} else {
			return super.contains(location, file);
		}
	}

	@Override
	public FileObject getFileForInput(Location location, String packageName, String relativeName)
			throws IOException {
		if (location == StandardLocation.SOURCE_PATH) {
			return null;
		}
		return super.getFileForInput(location, packageName, relativeName);
	}

	@Override
	public JavaFileObject getJavaFileForInput(
			Location location, String className, JavaFileObject.Kind kind) throws IOException {
		if (location == StandardLocation.SOURCE_PATH) {
			String packageName = StringSearch.mostName(className);
			String simpleClassName = StringSearch.lastName(className);
			List<SourceClassTrie.SourceNode> classes = module != null ? module.listClassesFromSourceDirs(packageName, scope) : emptyList();
			for (SourceClassTrie.SourceNode node : classes) {
				final Path path = node.getFile();
				if (path.getFileName().toString().equals(simpleClassName + kind.extension)) {
					if (!Files.exists(path))
						return null;

					return new SourceFileObject(path);
				}
			}
			// After the Java sources: a class written in Java wins over a stub of the same name.
			final Path stub = kind == JavaFileObject.Kind.SOURCE ? kotlinStubs.find(className) : null;
			if (stub != null) {
				return new SourceFileObject(stub);
			}
			// Fall through to disk in case we have .jar or .zip files on the source path
		}
		return super.getJavaFileForInput(location, className, kind);
	}

	@Override
	public boolean hasLocation(Location location) {
		return location == StandardLocation.SOURCE_PATH || super.hasLocation(location);
	}

	@Override
	public String inferBinaryName(Location location, JavaFileObject file) {
		if (location == StandardLocation.SOURCE_PATH) {
			SourceFileObject source = (SourceFileObject) file;
			String stubClassName = kotlinStubs.classNameOf(source.path);
			if (stubClassName != null) {
				return stubClassName;
			}
			String packageName = packageNameOrEmpty(source.path);
			String className = removeExtension(source.path.getFileName().toString());
			if (!packageName.isEmpty()) {
				className = packageName + "." + className;
			}
			return className;
		}

		return super.inferBinaryName(location, file);
	}

	@Override
	public Iterable<JavaFileObject> list(
			Location location, String packageName, Set<JavaFileObject.Kind> kinds, boolean recurse)
			throws IOException {
		if (location == StandardLocation.SOURCE_PATH) {
			if (this.module == null) {
				return emptyList();
			}

			final ClassTrie.Node node = module.javaSourceClasses(scope).findNode(packageName);
			final Stream<ClassTrie.Node> nodes;
			if (node == null || node.isClass()) {
				nodes = Stream.empty();
			} else if (recurse) {
				nodes = node.allClassNodes().stream();
			} else {
				nodes = node.getChildren().values().stream();
			}

			final Stream<JavaFileObject> stream = nodes
					.filter(it -> it instanceof SourceClassTrie.SourceNode)
					.map(it -> asJavaFileObject((SourceClassTrie.SourceNode) it))
					.filter(Objects::nonNull);
			final Stream<JavaFileObject> stubs = kinds.contains(JavaFileObject.Kind.SOURCE)
					? kotlinStubs.list(packageName, recurse).stream().map(SourceFileObject::new)
					: Stream.empty();

			return Stream.concat(stream, stubs)::iterator;
		}

		return super.list(location, packageName, kinds, recurse);
	}

	/** The stubs of the Kotlin sources this compiles against. */
	@NonNull
	public KotlinStubSourcePath getKotlinStubs() {
		return kotlinStubs;
	}

	public void setContext(final Context context) {
		fileManager.setContext(context);
	}

	public void setLocationLogError(Location location, Iterable<File> searchPath) {
		try {
			fileManager.setLocation(location, searchPath);
		} catch (IOException e) {
			LOG.error("Unable to set location", e);
		}
	}

	@VisibleForTesting
	boolean isClosed() {
		return closed;
	}

	private JavaFileObject asJavaFileObject(SourceClassTrie.SourceNode node) {
		final Path path = node.getFile();
		if (!Files.exists(path))
			return null;

		// TODO erase method bodies of files that are not open
		return new SourceFileObject(node.getFile());
	}

	private void closeLogError() {
		try {
			close();
		} catch (IOException e) {
			LOG.warn("Failed to close SourceFileManager", e);
		}
	}

	/**
	 * Closes this manager under its compile lock, so the close never overlaps a compile step (post, get or run) or a compiler's teardown on it; it can still land between a compile's post and its get. Never waits: clearCache() runs at shutdown, which must not block (ILanguageServer.shutdown), so while a compile holds the lock the close runs on a thread of its own once the lock is free.
	 */
	private void closeOnceFree(final Runnable onClosed) {
		if (compileLock.tryLock()) {
			try {
				closeLogError();
			} finally {
				compileLock.unlock();
				onClosed.run();
			}
			return;
		}

		final Thread deferred = new Thread(() -> closeWhenLockFree(onClosed), "SourceFileManagerClose");
		deferred.setDaemon(true);
		deferred.start();
	}

	private void closeWhenLockFree(final Runnable onClosed) {
		compileLock.lock();
		try {
			closeLogError();
		} catch (Throwable err) {
			// Uncaught, it would end the process.
			LOG.warn("Failed to close SourceFileManager", err);
		} finally {
			compileLock.unlock();
			onClosed.run();
		}
	}

	@NonNull
	private Set<File> configureClasspaths(final ModuleProject module) {
		if (module == null) {
			return emptySet();
		}

		if (module instanceof AndroidModule androidModule) {
			setLocationLogError(StandardLocation.PLATFORM_CLASS_PATH, AndroidProjectExtsKt.getBootClassPaths(androidModule));
		}

		return module.getCompileClasspaths(scope, false);
	}

	private void listLocations(final EnumSet<StandardLocation> locations) {
		for (StandardLocation location : locations) {
			try {
				fileManager.cacheLocation(location);
			} catch (Exception e) {
				// Ignored
				LOG.debug("Failed to list location: {}", location, e);
			}
		}
	}

	private String packageNameOrEmpty(Path file) {
		return this.module != null ? module.packageNameOrEmpty(file, scope) : "";
	}

	private String removeExtension(String fileName) {
		int lastDot = fileName.lastIndexOf(".");
		return (lastDot == -1 ? fileName : fileName.substring(0, lastDot));
	}

	private record Key(ModuleProject module, ArtifactScope scope) {}
}
