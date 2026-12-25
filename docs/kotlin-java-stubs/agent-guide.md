# Agent guide for Kotlin-to-Java stubs

This is the continuation guide for future AI agents and contributors. Read it and every document
linked from README before changing this feature.

## Before changing code

1. Fetch the current branch head; do not assume a remembered commit is still the tip.
2. Inspect actual source and Gradle dependencies. Never invent a method or overload from an old plan.
3. Check implementation status; do not describe planned components as implemented.
4. Preserve unrelated changes and repository conventions.

## Repository workflow

- Continue on feat/kotlin-java-stubs unless the user changes the branch.
- Never force-push or rewrite history.
- Use logically grouped commits, not one commit per line or one giant unrelated commit.
- Update relevant Markdown in the same logical change as code.
- Do not open a PR unless requested or the feature is complete and the user agrees.
- Never claim a build, test, push, or review without tool evidence.

## Hard technical constraints

- :lsp:kotlin owns Analysis API extraction; :core:app owns orchestration and persistence.
- Neither language service may depend on :core:app.
- Use withLiveKtFileAsync and LiveKtFile.analyzing; do not use unpinned PSI for semantic extraction.
- Keep the live-file pin and analysis session short.
- Never let PSI, KaSession, KaSymbol, or KaType escape analysis.
- Generate the complete output set per source, not incremental fragments.
- Carry the hash of the exact analyzed source snapshot and verify before persistence.
- Queue save-all as one atomic batch; do not enqueue/signals one file at a time.
- Serialize commits per module and coalesce duplicate pending paths.
- Keep stubs outside Gradle source roots and the real Java source trie.
- Invalidate Java compiler/file-manager caches when generated sources change.
- Treat metadata as untrusted and constrain all read/write/delete operations to owning roots.

## Known issues to revisit

- KotlinStubManager.reconcile currently skips malformed metadata when parsing returns null.
- The generator currently supports only a conservative subset of Kotlin/JVM ABI; see kotlin-analysis.md.
- File-level @JvmName and declaration-level JVM annotations are not emitted yet.
- Per-module synchronization is process-local and not a crash-safe multi-file transaction.
- Recovery after a crash between replacing outputs and writing metadata needs an explicit strategy.
- Java compiler/file-manager cache invalidation is not wired.
- Save/delete/rename/project-open events are not connected to the manager.
- Generator tests cover basic facades, ordinary classes, constructors, properties, visibility, and primitive boxing; queue and manager tests are still missing.
- Verify every API against the current checked-out source.

## Safe implementation sequence

1. Harden and test persistence/metadata.
2. Expand and verify the plain-data generator result and supported Java ABI mapping in :lsp:kotlin.
3. Add manager and queue unit tests, including source-hash races and batch coalescing.
4. Wire save, save-all, create, delete, rename, and project-open lifecycle.
5. Add targeted javac cache invalidation.
6. Add end-to-end Java completion tests.
7. Update status, docs, and run relevant Gradle tasks.