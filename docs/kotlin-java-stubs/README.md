# Kotlin declarations in Java completion

Java code in the editor can use Kotlin classes as soon as the `.kt` file is saved, without a build.
javac cannot read Kotlin, so each saved Kotlin file gets Java source stubs, and the Java language
server finds those on its source path.

## Reading order

1. [Architecture](architecture.md): the parts, who owns what, and the decisions with what was rejected.
2. [Generation](kotlin-analysis.md): light classes, the renderer, what a stub holds and leaves out.
3. [Lifecycle and queue](lifecycle.md): events, batches, ordering, retries, project open.
4. [Storage](metadata.md): directories, records, crash safety, reconciliation.
5. [Java language server](javac-integration.md): source path, scopes, invalidation.
6. [Testing](testing.md): what is covered, how to run it, what was run.
7. [Agent guide](agent-guide.md): rules and traps for whoever changes this next.

## Status

| Area | State |
|---|---|
| Generation from light classes | Done, tested by compiling Java against the stubs |
| Storage, records, reconciliation | Done, tested |
| Queue, save-all batches, priorities, retries | Done, tested |
| Save, create, delete, rename, project open, build finished | Wired in `KotlinStubCoordinator`, tested with a fake generator |
| Java source path, class names, imports, cache invalidation | Done, tested through a real Gradle project |
| Start after class indexing | Done, tested; `JarIndexingService.refresh` itself has no test |
| Progress in the editor | Shown by `BaseEditorActivity` like indexing; the text logic is tested, the screen is not |
| On a device | Not tried yet |

Update this table with the code. A class that exists is not a feature that works.

## Known limits

- **Types that depend on another file.** `fun make() = Other().value` infers its type from another file,
  and `val id: Alias` expands a `typealias`. Changing only that file does not regenerate this one, not
  even after a build or sync, until it is saved with a change.
- **Go to definition** from Java to a Kotlin declaration does nothing, as before this feature. It must
  not open the stub; mapping it to the Kotlin source is future work.
- **Unsaved edits** are not visible to Java, by design: stubs describe what is on disk.
- **`internal` members** of a class are left out, because their JVM names are mangled.
- Kotlin scripts (`.kts`) produce no stubs.
