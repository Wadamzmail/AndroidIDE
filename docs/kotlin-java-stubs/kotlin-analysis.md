# Kotlin Analysis API and Java ABI generation

## Analysis lifetime

The generator belongs in :lsp:kotlin, where the Kotlin compiler and symbol index already exist.
Do not create a second standalone compiler project. Resolve the compilation environment, then use
KtSymbolIndex.withLiveKtFileAsync(path). Inside its callback use LiveKtFile.analyzing(...) with an
appropriate AnalysisPriority and cancellation checker. Traverse declarations and resolve semantic
types inside that session. Convert results to plain immutable data before returning.

Check LiveKtFile.isStale before accepting output. A live-file pin freezes one PSI instance for the
scope and can create a staleness window for other callers. Keep the scope short. Never hold a pin
while writing files, waiting on queue locks, or doing unrelated I/O.

## Objects that must not escape

Do not retain KaSession, KaSymbol, KaType, type projections, PSI declarations, KtFile references,
or compiler services beyond their owning analysis/compiler lifetime. Return only plain values such
as strings, booleans, enums, immutable collections, and generated Java source text.

## Generator result contract

The generator should return the normalized source identity, the hash of the exact saved source
snapshot associated with analysis, a complete map of relative stub paths to Java contents, and
optional diagnostics for unsupported constructs.

A missing compiler environment or unavailable PSI is not the same as a valid source that produces
no Java-visible declarations. Do not use an empty map to mean analysis unavailable: a successful
empty result should remove old outputs for that source.

## Java ABI is not Kotlin syntax

Explicitly handle or deliberately exclude and test: package declarations and file facades; top-level
functions/properties; classes, interfaces, objects, enums, annotation classes; primary/secondary
constructors; nested and inner classes; companion objects; visibility and internal mangling;
generic parameters/bounds; declaration-site variance and Java wildcards; nullability; primitive
boxing; arrays; Unit/Void; property accessors; extension receiver lowering; suspend continuation
lowering; default arguments and overloads; @JvmName, @JvmStatic, @JvmField, @JvmOverloads,
@JvmSynthetic; multifile facades; value classes; sealed/final/open/abstract modifiers; throws
annotations; escaped Kotlin identifiers and Java keyword collisions.

Do not blindly translate Kotlin declarations. Prefer omitting a declaration with a diagnostic over
emitting a misleading Java signature. Stub bodies must be minimal and type-correct for javac and
must never represent executable Kotlin behavior.

## First-version scope

Write down the supported subset and unsupported cases before implementation. Expand incrementally
with Kotlin fixtures and golden Java-source assertions. Do not parse Kotlin semantically with regex;
use PSI for syntax and Analysis API for resolved symbols and types.

## Initial generator implementation

The first generator entry point is `KotlinLanguageServer.generateJavaStubs(Path)`. It resolves the active `CompilationEnvironment` and delegates to `KotlinJavaStubGenerator` in the Kotlin LSP module. The generator uses `KtSymbolIndex.withLiveKtFileAsync`, then runs extraction inside `LiveKtFile.analyzing` at `AnalysisPriority.INDEXING`.

The generated result is a plain DTO containing the SHA-256 of the exact saved source bytes and a map of relative Java paths to Java source text. The generator compares the pinned PSI text with the disk snapshot (normalizing only UTF-8 BOM and line endings) before rendering. A mismatch or stale pin returns no result. A scheduler preemption is retried once after waiting for the edit barrier, with a newly acquired pin. The same job-backed `ICancelChecker` is passed into declaration rendering and checked between top-level and class-member declarations, so large files remain cooperatively cancellable during source projection.

### Current deliberately supported surface

- Public/protected top-level functions and properties in a Kotlin file facade (including extension functions, with the receiver rendered as the first Java parameter).
- Public/protected top-level ordinary classes and interfaces.
- Direct functions and properties declared in those classes (including member extension functions, with their extension receiver as an explicit parameter).
- Primary and secondary constructor parameter lists; primary-constructor `val`/`var` parameters also produce accessors.
- Kotlin primitive, nullable primitive, common collection, array, and generic type renderings.

Classes with explicit supertypes are currently omitted. Inheritance is not flattened or approximated, because emitting a class without its real `extends` / `implements` contract would mislead javac.

### Current omissions

This is an initial source-level projection, not a complete Kotlin/JVM ABI implementation. It omits object/companion declarations, enum and annotation classes, nested classifiers, type aliases, suspend functions, internal declarations, data classes, value classes, multifile facade details, and JVM annotations such as `@JvmName`, `@JvmStatic`, `@JvmField`, `@JvmOverloads`, and `@JvmSynthetic` (declarations carrying these annotations are currently omitted rather than guessed). Files using file-level `@file:JvmName` are currently omitted from facade generation. It also does not yet model all wildcard variance, type-parameter bounds, platform types, or compiler-generated bridge signatures. Extend the generator only alongside focused tests for the resulting JVM signature.


### Generator tests

`KotlinJavaStubGeneratorTest` uses the real test Analysis API environment to cover top-level facade members and extension receivers, ordinary classes, constructor parameters, JavaBean property accessors, visibility filtering, data/value-class omission, and primitive boxing. Keep these tests focused on source declarations and add separate fixtures for every new JVM annotation or lowering rule.
