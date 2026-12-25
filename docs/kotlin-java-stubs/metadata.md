# Storage

```text
<module>/.idea/completion/
  .gitignore                    "*", because the usual "/.idea" rule covers only the root project
  kotlin-stubs/                 main
    com/example/User.java
  kotlin-stubs-unitTest/        one directory per other scope, named by ArtifactScope.moduleSuffix
  metadata/kotlin/
    <sha256 of sourcePath>.json
```

## Record, schema 2

| Field | Meaning |
|---|---|
| `schemaVersion` | 2. Any other version is discarded and its source regenerated |
| `sourcePath` | Kotlin file relative to the module, `/`-separated. The identity of the record |
| `sourceHash` | SHA-256 of the saved bytes the stubs were generated from |
| `scope` | `ArtifactScope.key`, which decides the stub directory |
| `generatorVersion` | `KotlinJavaStubGenerator.VERSION` at the time |
| `hasUnresolvedTypes` | Generate again when a build or sync may have fixed it |
| `generatedStubs` | Sorted paths relative to the stub directory |

A list, because one Kotlin file can hold many classes with any names. That is also why the stub's file
name alone cannot tell which source it came from.

## Update

1. Reject the result if the bytes on disk no longer hash to `sourceHash`.
2. Delete the record.
3. Write each stub whose text differs, through a temporary file and an atomic move.
4. Delete the source's earlier stubs that are not in the new set and that no other record owns.
5. Write the record.

A crash anywhere between 2 and 5 leaves files without a record. Reconciliation deletes them and generates
the source again, so no rollback is needed.

## Shared stubs

The files of a multifile facade own the same stub. When one of them stops owning it, the file stays and
its content still has that source's members, so the store returns the other owners to be regenerated.

## Reconciliation

Runs in the background, after the Kotlin compiler is ready. For each module:

1. Hash every Kotlin source the selected variant compiles.
2. Delete the record and stubs of each source that is gone, changed, moved to another scope, or written
   by another generator version. They may describe classes that no longer exist.
3. Delete every file in a stub directory that no record owns.
4. Queue the sources with no valid record or with unresolved types.

## Trust

Records can be edited by hand or damaged. One is used only if its name matches its source path, the source
is inside the module, the scope is known, and every stub path stays inside its stub directory. Otherwise
the record is deleted, and nothing it names is touched except as an orphan inside the stub directory.
