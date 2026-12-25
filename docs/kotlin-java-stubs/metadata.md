# Storage and metadata format

## Directory layout

```text
<module>/
  .idea/
    completion/
      kotlin-stubs/
        com/example/Foo.java
      metadata/
        kotlin/
          <sha256-of-module-relative-source-path>.json
```

The stub directory is a Java source root for Java LSP only. It is not added to Gradle sourceSets,
Android build inputs, or Kotlin compiler source roots. Metadata is stored separately so javac sees
only .java files and the reconciler can track ownership without parsing generated source.

## Ownership record

Schema version 1 contains:

| Field | Meaning |
|---|---|
| schemaVersion | Metadata schema version; currently 1 |
| sourcePath | Module-relative Kotlin path using forward slashes |
| sourceHash | SHA-256 of the saved source bytes |
| generatedStubs | Sorted relative .java paths owned by this source |

The metadata filename is SHA-256 of the UTF-8 module-relative source path. The source path is the
identity; generated class names are not a safe ownership key because one source can emit multiple
classes/facades and multifile facades can be shared.

## Path safety

All paths read from metadata or supplied by the generator are untrusted:

- Source paths must be relative, normalize inside the module root, and end in .kt.
- Stub paths must be relative, normalize inside the stub root, and end in .java.
- Resolve and normalize before every write/delete; verify the result starts with the expected root.
- Reject blank paths, absolute paths, traversal, and normalized duplicates.
- Persist forward slashes for portability.
- Never delete outside this feature-owned stub root.

The current manager has an initial safe-path check; strengthen and test it before treating metadata
as hardened against malformed or manually edited files.

## Per-source replacement protocol

1. Validate source and every generated relative path.
2. Capture the hash of the exact source snapshot analyzed by the generator.
3. Verify the saved source still has that hash.
4. Stage every output in a temporary file under its destination directory.
5. Replace staged outputs.
6. Atomically replace metadata last.
7. Delete old outputs no longer present, only if no other valid metadata record owns them.
8. Clean temporary files on every success/failure path.

Metadata-last prevents a record from advertising files that were never written, but does not make
multiple output replacements a single filesystem transaction. A crash can leave mixed old/new
outputs; recovery must be explicitly designed and tested.

## Deletion and shared outputs

Remove metadata first, then delete only outputs not listed by any remaining valid ownership record.
This protects shared outputs such as multifile facade sources. Never trust malformed metadata paths
for deletion. Quarantine or remove malformed metadata with a warning; do not leave it forever.

## Reconciliation

For each metadata record: parse and validate; resolve source under module root; confirm it belongs
to a Kotlin source root; confirm it exists; recompute SHA-256; compare with sourceHash. If stale,
remove metadata and delete outputs with no remaining owner. Consider orphan files under the
feature-owned stub root, but never recursively clean arbitrary paths outside it.

## Hash consistency

The current manager calculates the hash during persistence. The final generator/queue contract must
carry the hash of the exact saved source snapshot analyzed and the manager must verify it again
immediately before commit. Otherwise old generated text can be recorded with a newer source hash.

## Schema evolution

Increment SCHEMA_VERSION when the schema changes. Document migration/invalidation, handle unknown
future versions conservatively, and test old/current/malformed/future records.