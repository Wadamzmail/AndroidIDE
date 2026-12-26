# Lifecycle and queue

`LspHandler.registerLanguageServers` starts `KotlinStubService`, and `destroyLanguageServers` stops it
before the servers go away. With the Kotlin server turned off in preferences, nothing starts.

## Events

| Event | Result |
|---|---|
| Save (`DocumentSaveEvent`) | Generate that file |
| Save-all (`EditorHandlerActivity.saveAllResult`) | Generate all saved files as one batch |
| Replace in files (`FileContentChangedEvent`) | Generate that file |
| Create or paste, file or directory | Generate every `.kt` in it |
| Delete, file or directory | Remove every recorded source under it |
| Rename or move | Remove and generate in one batch |
| Kotlin compiler ready (project open, sync, variant change) | Reconcile every module |
| Build finished | Reconcile: a build can create classes that did not resolve |

Closing a document does nothing.

## After indexing

Generation starts when class indexing ("Indexing classes" in the status line) has ended, so the two do
not compete for the CPU while a project opens. Reconciliation waits before it deletes anything, and the
queue waits before each file. A build that starts indexing again therefore pauses a run half way, and a
file saved during indexing is generated once it ends.

`IndexingServiceManager.awaitIndexed()` is what they wait on. `state` would not do: it is `Idle` until a
pass has submitted its first JAR, which is exactly when a project opens. So a pass is opened when it is
requested, before its coroutine is launched, and `onProjectSynced` and `onBuildCompleted` hold one until
the services they start have requested theirs. `GradleBuildService` calls `onBuildCompleted` before it
posts `BuildCompletedEvent` for the same reason. Closing the project releases every waiter.

## Save-all is atomic

`saveBatch` collects the files the save reports. Save events that arrive meanwhile join it, because the
editor posts them one at a time from another thread. At the end the whole set goes to the queue under one
lock, followed by one wake-up. If the save fails half way, what was saved is still queued.

An event that arrives after the batch ended costs one hash comparison: the file is already current.

## Order

- One worker takes one request at a time.
- `USER` requests (editor events) run before `BACKGROUND` ones (reconciliation).
- Requests are keyed by file. The newest replaces an older one, whether it generates or removes. A
  background request never replaces a user's.
- A result is dropped if a newer request for the file arrived during its analysis, and the store rejects
  it if the bytes on disk no longer match its hash.

## Skipping work

- A file whose record matches its hash, scope and generator version is not analyzed.
- A stub whose text did not change is not written, and Java is not told. Editing a method body therefore
  costs one background analysis and disturbs nothing.

## Failures and retries

- An exception or `Error` from one file is logged and the worker goes on.
- Preemption by the editor arrives as a `CancellationException`. The worker checks its own job before
  treating it as the end.
- `RETRY` puts a file back after 250 ms, doubling up to 10 s, at most 8 times. After that the file waits
  for its next save or reconciliation.
- A closed file whose PSI another request has pinned, such as find usages, cannot be reloaded yet and is
  retried. An open file is not: its next save generates it.
- Stopping drops the queue. Reopening the project finds what is missing.

## Telling Java

`flush` runs when the queue empties, and at most every 3 seconds during a long run, so a first project
open shows classes as they come instead of all at the end.

## Progress

`KotlinStubService.progress` emits `KotlinStubProgress(current, completed, total)`, and an idle value
between projects. A run is reported only after 500 ms, or the status would flash on every save.

`BaseEditorActivity` shows it the way it shows indexing: the same progress bar, and "Generating Kotlin
stubs (4/20)" in the same status slot. A build, project setup or debugger start owns the slot first, then
indexing, then stubs. `EditorViewModel.updateBackgroundStatus` puts back the message the text replaced,
such as a build result, when the last of the two ends.
