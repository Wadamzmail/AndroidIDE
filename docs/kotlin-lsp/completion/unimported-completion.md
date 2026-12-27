# Unimported completion

Offers declarations the file cannot name yet and adds the import when one is chosen.

## Where declarations come from

| Source | Holds | Read by |
|---|---|---|
| `env.unimportedSymbolIndexes` | Kotlin sources, class files the build generated, libraries; in that order | SQL queries |
| `JavaSourceClasses` | Java sources of the module and its dependencies | `ModuleProject.javaSourceClasses(scope)`, the same trie the Java language server uses |

The indexes do not hold Java sources. Without `JavaSourceClasses` a Java class of the project was offered
only after a build, and then only from a dependency's output. It serves three places: scope completion,
completion inside an `import`, and the "Import" quick fix (`AddImportAction`).

The trie knows names, not kinds or visibility, so each match is parsed. `JAVA_SOURCE_CLASS_LIMIT` bounds
that for one request.

## Scope completion

`collectUnimportedSymbolMatches` takes exact names first, then prefixes, and in each stage Java sources,
then the indexes. A declaration that is already in scope is not offered a second time. Choosing a class in scope adds an import only when
another class takes its name, such as one of the file's own package over a star import.

## Extensions after a dot

`IndexedExtensions` reads the names of the extensions declared for the receiver's type and supertypes once.
`extensionCallableCandidates` looks those names up in the file's scopes; what no scope has is fetched from
the index, up to 50 names per query. One query per name ran a hundred of them right after a dot.

- On a nullable receiver, `s.` offers only extensions of a nullable type. `s?.` offers both.
- A member extension of a class needs that class as an implicit receiver; one of an object does not.

## Known limits

- Nested Java classes are not offered by their own name, only through the outer class. Finding them means
  reading every Java file.
- Static members of a Java source class are not offered inside an `import`.

## Tests

`ProjectCompletionTest` runs whole requests in a synced project with Java and Kotlin sources.
