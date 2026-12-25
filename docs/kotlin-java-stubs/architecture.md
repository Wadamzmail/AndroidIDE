# Architecture and module boundaries

## Problem

AndroidIDE has two different language services: Kotlin LSP uses Kotlin compiler infrastructure and
the Kotlin Analysis API; Java LSP uses javac. A .kt file cannot be passed to javac as a Java
compilation unit. Java completion still needs to resolve Java-visible declarations from Kotlin
source in the current module and its compile dependencies. Generated Java stubs form this boundary.

## Target data flow

```text
Kotlin save / save-all / create / rename
                 |
                 v
       Kotlin LSP lifecycle event
                 |
                 v
       per-module generation queue
       (atomic batch enqueue, coalescing)
                 |
                 v
      Kotlin Analysis API generator
      (pinned LiveKtFile + KaSession)
                 |
                 v
       plain generated-stub result
                 |
                 v
          KotlinStubManager
       (files + ownership metadata)
                 |
                 v
      .idea/completion/kotlin-stubs
                 |
                 v
         Java SourceFileManager
              SOURCE_PATH
                 |
                 v
             javac completion
```

This is the target architecture. The initial generator and queue now exist, but they are not wired together or connected to save/delete/rename/project-open events yet.

## Module ownership

### :subprojects:projects

ModuleProject owns the module path contract through getJavaStubsSourceDir(). It must not generate
files or depend on Kotlin Analysis API. The path stays under .idea/completion, outside Gradle source
roots.

### :lsp:kotlin

Owns semantic extraction. The initial KotlinJavaStubGenerator resolves through KtSymbolIndex.withLiveKtFileAsync and analyzes through LiveKtFile.analyzing at INDEXING priority. It currently emits a conservative subset of top-level facades and ordinary classes/interfaces without explicit supertypes. Convert all analysis objects into immutable plain data before leaving the analysis callback. Do not persist files here.

### :core:app

Owns orchestration: the initial KotlinStubGenerationQueue and KotlinStubManager exist, including atomic enqueueBatch and source-hash validation. Save/save-all/delete/rename event wiring, project-open reconciliation, and eventual progress integration remain outstanding. Do not perform generation or
filesystem work on the UI thread. The app's designated editor/project progress integration point
will be selected later; do not invent a separate Activity-level progress UI now.

### :java:lsp

Consumes generated Java sources. Add current-module and compile-dependency stub roots to javac
SOURCE_PATH. Enumerate generated files through the standard file manager; do not insert them into
the real Java source trie. Refresh compiler/file-manager caches after changes.

## Dependency direction

Allowed: core:app -> lsp:kotlin; core:app -> java:lsp; core:app -> subprojects:projects;
java:lsp -> subprojects:projects; lsp:kotlin -> subprojects:projects.

Forbidden: either language service depending on core:app, a Kotlin LSP <-> Java LSP cycle, or passing
app-owned queue/manager implementation classes into language-service modules. Put a genuinely shared
minimal data contract in a lower-level module only after inspecting its dependency graph.

## Why Java source stubs?

javac already resolves source declarations through SOURCE_PATH without requiring a project build.
Stubs preserve signatures, generic types, fields, and nested declarations. Generating bytecode would
require Kotlin compilation and build configuration, cost more, and blur the boundary between IDE
metadata and build outputs.

## Invariants

1. A Kotlin source owns zero or more generated Java files.
2. Ownership is explicit metadata, never inferred from generated class names.
3. A source update replaces its complete generated set.
4. Deletion removes only outputs not owned by another source.
5. Save-all is one atomic queue batch.
6. Work is serialized per module; modules may progress independently.
7. A newer saved source version must win over older in-flight work.
8. No Analysis API object escapes its session.
9. Stubs are never Gradle build inputs.
10. Failures are isolated per source and cannot strand the queue.