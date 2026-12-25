# Testing

```bash
./gradlew :core:app:testDebugUnitTest --tests '*completion.kotlin*'
./gradlew :lsp:kotlin:testDebugUnitTest --tests '*KotlinJavaStubGeneratorTest'
./gradlew :java:lsp:testDebugUnitTest --tests '*KotlinStub*'
```

| Suite | Covers |
|---|---|
| `KotlinStubStoreTest` | Updates, removals, shared stubs, reconciliation, interrupted writes, scopes, versions, path escapes, damaged records |
| `KotlinStubGenerationQueueTest` | Atomic batches, coalescing, newest wins, user before background, superseding, errors, preemption, retries, progress |
| `KotlinStubCoordinatorTest` | Project open, save-all across modules, a failed save-all, unchanged saves, directory delete, rename, files outside the variant |
| `KotlinJavaStubGeneratorTest` | Real Analysis API. Java code that uses the Kotlin declarations is compiled against the stubs with the JDK's javac |
| `KotlinStubSourcePathTest` | Directories created later, packages, class names, invalidation |
| `KotlinStubsIntegrationTest` | A real Gradle project: stubs added, changed, deleted, seen across modules, hidden from main, offered by name |

Test the generator by what Java code compiles, not by the stub's text. The text is free to change.

## Not covered

- The coordinator with the real Kotlin server: its tests use a fake generator.
- `KotlinStubService`, `LspHandler` and `EditorHandlerActivity` wiring.
- A device, including time and memory on a large project.

## Last run

2026-12-25, JDK 21: all unit tests of `:lsp:kotlin`, `:java:lsp`, `:core:app` and `:subprojects:projects`
passed. Replace this line when you run them again; a test not run is not a pass.
