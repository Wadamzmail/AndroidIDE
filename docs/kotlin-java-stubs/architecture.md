# Architecture

```text
save / save-all / create / delete / rename        project ready / build finished
                    |                                          |
                    v                                          v
             KotlinStubCoordinator  <-------------  reconcile every module
                    |  one atomic batch
                    v
          KotlinStubGenerationQueue     one worker, USER before BACKGROUND, waits for indexing
                    |
                    v
   KotlinLanguageServer.generateJavaStubs(path)
      KotlinJavaStubGenerator -> light classes -> JavaStubRenderer -> Java text
                    |
                    v
              KotlinStubStore           files + records, one per module
                    |  only if a file really changed
                    v
     JavaLanguageServer.onKotlinStubsChanged(modules)
                    |
                    v
   KotlinStubSourcePath -> SourceFileManager -> javac, class names, imports
```

## Who owns what

| Module | Class | Responsibility |
|---|---|---|
| `:subprojects:projects` | `ModuleProject` | Where stubs live, per scope. No generation. |
| `:lsp:kotlin` | `KotlinJavaStubGenerator` | Reads the saved file, analyzes it, returns plain text and a hash. |
| `:lsp:kotlin` | `JavaStubRenderer` | Prints a light class as Java. |
| `:core:app` | `KotlinStubCoordinator` | Turns events into batches; decides what is outdated. |
| `:core:app` | `KotlinStubGenerationQueue` | Order, coalescing, retries, progress. Knows nothing about Kotlin. |
| `:core:app` | `KotlinStubStore` | Files and records of one module. |
| `:core:app` | `KotlinStubService` | Connects the coordinator to the real servers; started and stopped by `LspHandler`. |
| `:java:lsp` | `KotlinStubSourcePath` | Looks stubs up for one compiler. |

`:core:app` depends on both language servers. Neither depends on the other or on the app: the
coordinator receives them as functions, which is also what makes it testable.

## Decisions

**Light classes, not a hand-written Kotlin-to-JVM mapping.** The bundled Analysis API contains
`symbol-light-classes`, and `analysis-api-fir.xml` registers its `KotlinAsJavaSupport`. That is the
compiler's own Java view of Kotlin, so `@JvmStatic`, companions, overloads, enums, variance, `suspend`
and inheritance come out right without code of ours. The first version of the generator mapped types by
parsing rendered strings and had to omit data classes, enums, objects, companions, nested classes and
any class with a supertype.

**Java source on disk, not virtual file objects or class files.** Files survive a restart, so opening a
project costs a hash per file rather than an analysis per file. Class files would need a bytecode writer.

**One queue for the project, not one per module.** `AnalysisScheduler` runs one Kotlin analysis at a time
for the whole process. Several workers would only block several threads on that lock. One queue also lets
a save overtake a project scan, and keeps a save-all atomic when it spans modules.

**A separate source path for stubs, not the Java source trie.** The trie also answers "find usages" and
the layout editor, which must not offer generated files.

**Our own lookup, not javac's file manager.** `JavacFileManager` remembers a directory that did not exist
as missing, so a module's first stubs would stay invisible until the project was reopened.

## Invariants

1. A source owns its stubs through its record, never through file names.
2. No Analysis API or PSI object leaves the analysis: results are strings.
3. Stubs describe the saved bytes, and carry their hash.
4. Stubs are never build inputs and never appear in `getSourceDirectories`.
5. Main code never sees a test's stubs.
6. Java caches are dropped only when a stub file changed, and once per batch.
7. One file's failure never stops the queue.
8. Nothing is generated or deleted while classes are being indexed.
