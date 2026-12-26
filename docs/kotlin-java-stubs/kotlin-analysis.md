# Generating stubs

`KotlinLanguageServer.generateJavaStubs(path)` returns a `KotlinJavaStubResult`:

- `Generated(sourceHash, stubs, hasUnresolvedTypes)`. An empty map is a result: Java can see nothing in
  the file, so earlier stubs must go.
- `Unavailable(reason, canRetry)`. Nothing is known; keep what is stored.

## Steps

1. Wait for the newest source scan (`KtSymbolIndex.awaitSourceScan`). Before it, a name from a file not
   scanned yet does not resolve, and the wrong stub would be stored under a matching hash.
2. Read the bytes on disk.
3. Pin the PSI with `withLiveKtFileAsync` and analyze it at `INDEXING`, the lowest priority.
4. Compare the PSI text with the bytes, ignoring a BOM and line endings.
   - Open file with unsaved edits: `Unavailable`; saving it queues it again.
   - Closed file that git or the terminal changed: reload it through `onFileChangedOnDisk`, analyze once more.
5. Render each light class and hash the bytes.

A preempted analysis returns `Unavailable(canRetry = true)`; the queue decides when to try again.

## Which classes

- Every top-level class, interface, object, enum and annotation that is not `private`.
- The file facade when the file has top-level functions or properties. `createFacadeForSyntheticFile`
  builds it from this file alone. A `@JvmMultifileClass` facade uses `getLightFacade` instead, because
  its stub must hold the members of all its files.

## What the renderer does

It prints and makes no ABI decisions, with these exceptions:

| Case | Printed as | Why |
|---|---|---|
| Private members, names Java cannot write, names with `$` | Left out | Java cannot or should not call them |
| Private constructor | Kept | Without it javac adds a public one |
| Method body | `{ throw null; }` | Smallest body that type-checks |
| Constructor whose superclass has no empty one | `super(null, ...)` | javac checks it; a cast is added when the superclass has overloads |
| `const val` | Its literal | Java needs it for `switch` and annotations |
| Other `final` field | A non-constant placeholder such as `(int) (java.lang.Integer) null` | A literal would be folded as if it were the value |
| Abstract enum method | A body | The entries that implement it are not printed |
| `values()` and `valueOf()` | Left out | javac adds them |
| Interface `DefaultImpls` | Left out | Repeats the interface's own members |
| Annotation default | A placeholder valid for the type, with the required attributes of a nested annotation | Only whether one exists matters to the caller. `KClass<out List<*>>` has none, so that stub has an error |
| `@Deprecated` | Kept | The editor strikes it through |

`hasUnresolvedTypes` is set when a type does not resolve, such as a class only a build generates. The
stub is stored, and the file is generated again after the next build or project sync.

## Changing the output

Increase `KotlinJavaStubGenerator.VERSION` whenever the same source would render differently. Records of
another version count as outdated, so every project regenerates on its next open.
