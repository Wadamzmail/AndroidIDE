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