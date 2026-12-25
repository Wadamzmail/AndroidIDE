# Testing and verification plan

## Current status

No feature-specific automated tests have been added or run yet. Do not claim end-to-end behavior
based only on source inspection.

## Persistence manager

Use temporary module roots. Cover: update creates outputs/metadata; update removes obsolete outputs;
empty successful output removes previous outputs; deletion removes metadata and unshared outputs;
shared outputs remain while another record owns them; traversal/absolute/wrong-extension/blank/
normalized-duplicate paths are rejected; malformed/future metadata is handled safely; reconciliation
removes missing, changed, or out-of-root sources and preserves valid records; staging failures clean
temporary files; concurrent update/remove/reconcile calls preserve ownership.

## Queue

Use a deterministic fake generator. Cover: invalid batch is all-or-nothing; worker cannot observe a
partial batch; duplicate paths coalesce; repeated saves coalesce to latest; delete supersedes pending
generation; later save supersedes delete; a newer request during analysis prevents stale output from
becoming final; one failure does not stop later files; shutdown follows documented policy; large
save-all does not spawn one coroutine per file or unbounded wake-up messages.

## Generator

Use Kotlin fixtures and golden Java source assertions for top-level facades, classes/interfaces/
objects/enums/annotations, constructors, generic bounds, nullability, arrays, primitive/boxed types,
property accessors, extension receivers, nested/inner/companion declarations, JVM annotations,
overloads, suspend functions, value classes, visibility, escaped identifiers, and unsupported cases.

## javac integration

Use Java fixtures that reference Kotlin declarations only through generated stubs. Test same-module
lookup, transitive compile dependency, main/test scope separation, recursive package listing,
fully-qualified class lookup, duplicate URIs, update invalidation, and deletion invalidation.

## Verification record

Run the narrowest Gradle tasks first: KotlinStubManager tests in :core:app, generator tests in
:lsp:kotlin, SourceFileManager tests in :java:lsp, then compile all changed modules and run relevant
suites. Record exact task names, results, and environmental limitations. A test not run is not a pass.

## Tests currently present

`KotlinJavaStubGeneratorTest` exercises the real Analysis API test environment for top-level facade functions/properties and extension receivers, ordinary class constructors and members, JavaBean property accessors, visibility filtering, data/value-class omission, and primitive boxing. These tests have been added but have not yet been run in this implementation session. There are no dedicated `KotlinStubManager`, `KotlinStubGenerationQueue`, `SourceFileManager`, or end-to-end Java completion tests yet.
