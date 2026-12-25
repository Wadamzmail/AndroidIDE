# javac source-path integration

## Source path

For a Java compilation in module M and scope S, SourceFileManager must expose Java source roots
compiled in M/S, M's own Kotlin stub root, and the stub roots of M's transitive compile module
dependencies. ModuleProject exposes getJavaStubsSourceDir(). Its actual dependency API is
getCompileModuleProjects() with no scope argument; do not call a non-existent scope overload.

## Keep the Java source trie clean

The Java source trie indexes real project Java sources. Generated Kotlin stubs are ephemeral IDE
metadata and must not be inserted there. The custom list(SOURCE_PATH, ...) must merge indexed Java
source objects with files enumerated by the standard file manager for stub roots. Deduplicate by
normalized URI, preserve kinds/recurse behavior, and handle packages with stubs but no Java trie node.

For contains, inferBinaryName, and getJavaFileForInput, do not assume every object is the custom
SourceFileObject; standard file-manager objects must be delegated safely.

## Module dependencies and scopes

A consumer sees only Kotlin declarations from its compile module dependencies, not arbitrary
workspace modules. Do not include runtime-only or unrelated roots. Confirm that transitive module
dependencies match the Java compiler's selected artifact scope.

Test main and test scopes separately. A cached file manager keyed only by module can leak test
sources into main completion; the existing cache key includes module and scope and must stay that way.

## Cache invalidation

Writing a file does not guarantee javac will discover it if compiler/file-manager state has cached
directory or package contents. On stub changes, invalidate the relevant compiler context/file manager
or publish a generation stamp observed by Java LSP. Prefer module-level invalidation and batch it once
per processed batch where safe; do not clear every module cache on every individual save.

This invalidation path is not yet implemented or verified. Do not mark javac integration complete
until Java completion resolves a declaration from a generated stub and update/delete tests prove
stale declarations disappear.

## Required behavior

- Added Kotlin source: Java completion resolves its Java-visible declarations.
- Changed source: changed signatures appear and removed declarations disappear.
- Deleted source: all owned declarations disappear unless another source still owns the output.
- Dependency source: declarations are visible to dependent Java modules.
- Test-only Kotlin declarations do not leak into main scope.