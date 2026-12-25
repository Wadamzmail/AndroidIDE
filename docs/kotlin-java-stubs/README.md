# Kotlin-to-Java completion stubs

> **Implementation status:** initial implementation in progress. Persistence, javac source-path integration, an Analysis API-backed generator, and an atomic per-module queue exist. Lifecycle wiring, cache invalidation, reconciliation startup, and end-to-end verification are still outstanding.

This directory documents the design and maintenance of the bridge that exposes Java-visible Kotlin
declarations to the javac-based Java language server. javac cannot parse Kotlin source files, so the
bridge generates Java source stubs that describe Kotlin declarations without translating bodies.

## Reading order

1. [Architecture](architecture.md) — module responsibilities, dependency direction, and data flow.
2. [Lifecycle and queue](lifecycle.md) — save, save-all, delete, rename, batching, and concurrency.
3. [Metadata and storage](metadata.md) — ownership, hashes, path safety, replacement, and recovery.
4. [Kotlin analysis](kotlin-analysis.md) — Analysis API lifetime and Java ABI generation.
5. [javac integration](javac-integration.md) — source paths, module dependencies, and cache invalidation.
6. [Testing](testing.md) — persistence, queue, generator, and integration test plans.
7. [Agent guide](agent-guide.md) — mandatory instructions for future contributors and AI agents.

## Current implementation inventory

| Area | Current state |
|---|---|
| Module stub directory | Implemented by ModuleProject.getJavaStubsSourceDir() |
| Persistence / metadata | Initial KotlinStubManager implementation exists |
| javac source path | Initial SourceFileManager integration exists |
| Kotlin Analysis API generator | Initial conservative generator exists; limited ABI subset and generator tests added |
| Per-module generation queue | Initial queue implementation exists; not yet wired to lifecycle events |
| Atomic save-all enqueue | Implemented by enqueueBatch; not yet wired to save-all |
| Save/delete/rename event wiring | Not implemented |
| Project-open reconciliation wiring | Not implemented |
| javac compiler cache invalidation | Not implemented |
| Automated tests | Initial generator tests exist; manager, queue, javac integration, and end-to-end tests remain outstanding |
| End-to-end verification | Not performed |

The status above must be updated whenever code changes. A class existing is not proof that its
lifecycle is wired or that the feature works end-to-end.

## Non-goals

- Stubs are IDE completion inputs, not Gradle build inputs.
- Stubs must not be written into user-owned Java/Kotlin source roots.
- Stubs are not compiled artifacts or runtime classes.
- The generator must not emulate Kotlin method bodies or execute user code.
- This bridge supplements Java completion; it does not replace Kotlin LSP completion.

## Directory contract

For each module, generated Java sources live under .idea/completion/kotlin-stubs and ownership
metadata lives under .idea/completion/metadata/kotlin. The module is the ownership boundary.
Dependency modules are read-only inputs to a consumer's Java compiler and own their own stub files.

## Change discipline

Every code change must update the relevant document here. Metadata schema, queue semantics, Analysis
API access, Java ABI mapping, javac lookup, and lifecycle changes require documentation and tests in
the same logical change.

## Generator entry point

The first Analysis API-backed generator is implemented in `:lsp:kotlin` as `KotlinJavaStubGenerator`, exposed through `KotlinLanguageServer.generateJavaStubs(Path)`. See [kotlin-analysis.md](kotlin-analysis.md) for its supported declaration surface and current ABI omissions. The app queue is not wired to this entry point yet.
