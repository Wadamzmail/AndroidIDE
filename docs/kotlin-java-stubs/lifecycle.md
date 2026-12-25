# Lifecycle, queue, and concurrency contract

## Required event mapping

| Event | Queue operation |
|---|---|
| Save one .kt file | Enqueue generation for that source |
| Save all | Enqueue the complete set as one batch |
| Create .kt | Enqueue generation when analyzable |
| Delete .kt | Enqueue removal for the old path |
| Rename .kt -> .kt | Enqueue old-path removal and new-path generation |
| Rename non-Kotlin -> .kt | Enqueue generation for the new path |
| Rename .kt -> non-Kotlin | Enqueue removal for the old path |
| Project/module open | Reconcile metadata and stale outputs |
| Compiler rebuild | Preserve pending work or re-enqueue when the new session is ready |
| LSP shutdown | Stop accepting work and follow an explicit drain/cancel policy |

A document close is not a deletion and must not remove generated stubs.

## Queue topology

The initial app-layer implementation is KotlinStubGenerationQueue. It uses one logical queue per Gradle module. One module worker serializes filesystem commits and
prevents concurrent generations from racing over shared metadata. Different modules may progress
independently, subject to Kotlin compiler scheduling and resource limits. Do not launch one coroutine
per saved file.

## Atomic batch enqueue

enqueueBatch(files) must have all-or-nothing visibility:

1. Normalize and validate the entire input collection before mutating queue state.
2. Deduplicate normalized paths within the batch.
3. Acquire the queue's short-lived state lock.
4. Insert or replace every path entry while holding that lock.
5. Release the lock.
6. Signal the worker once.

The worker must never observe only the first half of a save-all batch. Do not implement save-all as
a loop that calls enqueue(file) and signals after each file. If validation fails, none of that batch
is added. An empty valid batch is a no-op.

## Coalescing and ordering

Key pending work by normalized absolute source path. Multiple pending saves for one file coalesce
to the newest request. A later delete supersedes a pending generation; a later create/save may
supersede a pending delete only if the source exists and is eligible.

The worker drains a snapshot of pending work. Requests arriving during that snapshot belong to the
next drain. Never mutate the collection currently being iterated. Use a monotonically increasing
request revision (or equivalent identity) per source. Before committing generated output, verify
that the request has not been superseded. The manager must also verify the source hash captured by
the generator against the saved file immediately before commit.

## What atomic means

Atomicity applies to enqueue visibility, not to a multi-file filesystem transaction. Each source
has an independent persistence/metadata transaction. If one source fails, log and record that
failure, then continue with other sources in the batch. Do not roll back successful unrelated files.

## Backpressure

Keep a coalescing pending map and a conflated wake-up signal; the map is the source of truth. This
prevents thousands of redundant wake-up messages during save-all. Batch insertion must not parse,
hash, or walk the filesystem.

## Failure policy

- Catch failures around each source operation, not around the whole drain loop.
- Log source path, operation, and exception.
- Continue with remaining paths.
- Never retry permanent failures in a tight loop.
- Later save, project-open reconciliation, or explicit retry may enqueue again.
- Cancellation must not leave temporary files; the manager owns temporary-file cleanup.
- Failed paths are currently logged with their source path, operation, and batch ID. A queryable progress/failure state remains future work.

## Project-open reconciliation

After module layout/source roots are known and the Kotlin compiler is ready, run reconciliation off
the main thread. Validate source existence, source-root membership, and hash. Malformed metadata must
be handled safely rather than ignored forever.

## Progress integration

Expose queued count, current path, completed/failed counts, and batch identity without coupling the
queue to an Activity or View. The designated editor/project progress integration will consume it.

### Analysis cancellation and queue lifetime

Kotlin Analysis API scheduler preemption is represented by a `CancellationException` subtype, but it does not mean the module queue's coroutine has been cancelled. The queue must check its own coroutine context before deciding to terminate the worker: propagate cancellation only when the worker context is inactive; otherwise log the preempted request and continue draining. A preempted generation may be retried by the generator once; if it is preempted again, that request is abandoned and a later save/reconciliation can enqueue it again.
