# Agent guide

Read this and [architecture.md](architecture.md) before changing the feature.

## Rules

- Work on `feat/kotlin-java-stubs` unless told otherwise. Never force-push or rewrite its history.
- Group commits by change. Update these documents in the same commit as the code they describe.
- Never report a build or test as passing without having run it.
- Do not merge or open a pull request unless asked. PR #44 is the draft for this branch.

## Constraints

- `:lsp:kotlin` analyzes, `:core:app` decides and stores, `:java:lsp` reads. No dependency between the servers.
- Analyze only through `withLiveKtFileAsync` and `LiveKtFile.analyzing`, at `INDEXING`.
- Light classes are PSI: use them inside the analysis, return strings.
- Never call `onKotlinStubsChanged` per file.
- Add no JVM lowering to `JavaStubRenderer`. If a light class is wrong, find out why first.
- Increase `KotlinJavaStubGenerator.VERSION` when the output changes, and `SCHEMA_VERSION` when the record does.

## Traps

- `javac` caches a missing directory as missing. Do not put stub directories on its `SOURCE_PATH`.
- `ClassTrie.findInPackage` is recursive, and `SourceClassTrie.append` reads every file it is given.
- `AnalysisPreemptedException` is a `CancellationException`. Catching that type to stop a worker kills it
  the first time the user types.
- The platform asserts its own write action besides `project.write`. `notifyElementModifiedForPath` lacked
  it, so creating, deleting or externally changing a Kotlin file threw.
- `javax.tools` is missing from `android.jar`, so generator tests run `javac` as a process.
- `Stream.toList()` needs API 34; use `Collectors.toList()`.
- `IndexingState.Idle` does not mean indexing is over; it may not have begun. Use `awaitIndexed()`.

## Next steps

1. Try it on a device with a large project: time of the first open, memory, and the status line.
2. Regenerate files whose types depend on a changed file. A source hash cannot tell: the dependency has to
   be recorded, and saving a method body must stay free.
3. Go to definition from Java to the Kotlin source. The light element's `kotlinOrigin` has the offset.
