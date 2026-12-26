# Testing

```bash
./gradlew :core:app:testDebugUnitTest --tests '*completion.kotlin*'
./gradlew :lsp:kotlin:testDebugUnitTest --tests '*KotlinJavaStubGeneratorTest'
./gradlew :java:lsp:testDebugUnitTest --tests '*KotlinStub*'
```

| Suite | Covers |
|---|---|
| `KotlinStubStoreTest` | Updates, removals, shared stubs, reconciliation, interrupted writes, scopes, versions, path escapes, links, damaged records, two stores at once |
| `KotlinStubGenerationQueueTest` | Atomic batches, coalescing, newest wins, user before background, superseding, errors, preemption, retries, progress, waiting for indexing |
| `KotlinStubCoordinatorTest` | Project open, save-all across modules, a failed save-all, unchanged saves, directory delete, rename, files outside the variant |
| `KotlinJavaStubGeneratorTest` | Real Analysis API. Java code that uses the Kotlin declarations is compiled against the stubs with the JDK's javac |
| `KotlinStubServiceTest` | Short runs stay hidden, long ones show, closing the project ends them |
| `BackgroundStatusTest` | Indexing handing over to stubs, the replaced message, a build owning the slot |
| `IndexingSettledTest` (`:lsp:indexing`) | Waiting for requested passes, running jobs, a sync, a closed session |
| `DiagnosticCacheTest` | An analysis that overlaps a stub change is not kept |
| `KotlinStubSourcePathTest` | Directories created later, packages, class names, invalidation |
| `KotlinStubsIntegrationTest` | A real Gradle project: stubs added, changed, deleted, seen across modules, hidden from main, offered by name |

Test the generator by what Java code compiles, not by the stub's text. The text is free to change.

## Not covered

- The coordinator with the real Kotlin server: its tests use a fake generator.
- The wiring in `KotlinStubService.start`, `LspHandler`, `EditorHandlerActivity` and `BaseEditorActivity`.
- That `JarIndexingService.refresh` opens its pass before launching.
- A device, including time and memory on a large project.

## Last run

2026-12-26, JDK 21: all unit tests of `:lsp:indexing`, `:lsp:kotlin`, `:java:lsp` and `:core:app`
passed. Replace this line when you run them again; a test not run is not a pass.
