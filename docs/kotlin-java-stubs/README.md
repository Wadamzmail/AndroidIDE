# Kotlin-to-Java completion stubs

This document describes the first implementation layer for exposing Kotlin declarations to javac.

## Storage layout

Each module owns generated Java sources under `.idea/completion/kotlin-stubs`. Source ownership metadata is stored separately under `.idea/completion/metadata/kotlin`.

Each metadata record contains the module-relative Kotlin source path, the SHA-256 of the saved source contents, and every generated stub path owned by that source. The source path is the identity; it is not inferred from a generated class name or filename.

## Lifecycle contract

The Kotlin Analysis API layer is responsible for producing a complete set of Java stub contents for a saved `.kt` file. It passes that set to `KotlinStubManager.update`.

The manager stages generated files, replaces them, writes metadata last, and then removes obsolete outputs that no remaining metadata record owns. `remove` handles a deleted source. `reconcile` is intended to run off the UI thread when a module opens; it removes records whose source disappeared, left the module's Kotlin source roots, or has a different SHA-256.

The manager uses IO dispatching internally. Callers should not run file generation or reconciliation from the main thread.

## javac integration

`ModuleProject.getJavaStubsSourceDir()` exposes the module's generated source directory. `SourceFileManager` adds that directory and dependency-module stub directories to SOURCE_PATH. Generated files are enumerated by the standard javac file manager rather than the Java source trie, which remains an index of real project Java sources.

## Deliberate boundary

This layer does not yet invoke Kotlin Analysis API or subscribe to editor save/project lifecycle events. Those need to be wired through the Kotlin LSP's existing analysis scheduler and the app's project lifecycle in a follow-up, without bypassing Analysis API thread/lifetime rules.
