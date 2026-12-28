# Java language server

## Source path

Each `SourceFileManager`, one per module and scope, has a `KotlinStubSourcePath` over
`ModuleProject.getCompileJavaStubsSourceDirs(scope)`:

- this module's stub directory of every scope that `scope` sees;
- the main stubs of the modules it compiles against, transitively;
- the test-fixture stubs of modules whose fixtures it uses.

`SourceFileManager` asks it in `list`, `getJavaFileForInput`, `contains` and `inferBinaryName`, always
after the Java sources, so a class written in Java wins over a stub of the same name. Everything returned
is a `SourceFileObject`, like any Java source.

`-Xprefer=source` was already set. It makes a stub win over the class the last build left on the classpath.

## Names the user has not typed yet

`ClasspathTypeLookup` (class name completion and "add import") and `ImportCompletionProvider` search the
stub classes too. Without this a Kotlin class would resolve once written but never be suggested.

## Invalidation

`JavaLanguageServer.onKotlinStubsChanged(modules)`:

1. makes the stub paths list their classes again;
2. drops every compiler whose module changed or compiles against one that did. Marking it stale is not
   enough, because a `ReusableContext` keeps the classes it has read across compiles. They are not
   destroyed: a request may be between `compile` and `get`, and destroying would clear its result;
3. resets the completion cache;
4. forgets diagnostic timestamps. They compare the Java file's own time, which a Kotlin change leaves
   alone. An analysis already running does not store its result (`DiagnosticCache.generation`);
5. analyzes the open file again.

It waits for a class listing in progress, so call it from a background thread.

## Go to definition

A stub (`ModuleProject.isJavaStub`) is never opened: edits to it are lost on the next save. Instead
`DefinitionProvider` describes the element as a `JavaDeclaration`, and `KotlinStubService` answers it:

1. `KotlinStubStore.sourcesOf` finds the Kotlin sources of the stub in the module's records;
2. `KotlinLanguageServer.findJavaDeclaration` finds the member among the light classes of that source, the
   ones the stub was rendered from, and returns the place of its `kotlinOrigin`.

A member with no Kotlin declaration of its own (a default constructor) leads to its class, and a
file facade to the start of its file. While the Kotlin server is not running, nothing is found.
