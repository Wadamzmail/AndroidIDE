# Kotlin override member completion

## Goal

Offer inherited overridable functions and properties while completing a name in a Kotlin class or object body. Selecting a candidate inserts a complete override declaration rather than an ordinary call expression.

The behavior is intended to cover the common Android Studio workflow, for example completing `onCreate` in a subclass of `AppCompatActivity`.

## Request flow

1. `KotlinCompletions.collectScopeCompletions` gathers normal scope candidates.
2. It invokes `collectOverrideCompletions` after the regular scope, unimported-symbol, snippet, and keyword candidates have been collected.
3. `collectOverrideCompletions` checks `AnalysisContext.declarationContext`. It returns immediately unless the cursor is in `CLASS_BODY` or `OBJECT_BODY`. The context resolver checks the current `KtElement` before its ancestors, because a completion leaf can resolve directly to the enclosing `KtClassBody`; skipping that element incorrectly classifies the position as top-level.
4. The provider resolves the nearest containing `KtClassOrObject`, verifies the caret is inside that class's own body, obtains its `KaClassSymbol`, and queries the class member scope.
5. Inherited callable candidates are filtered, rendered, and inserted before normal same-name method/function/property/field items. This prevents selecting the ordinary completion item instead of the generated override.

The provider uses the Kotlin-embeddable PSI `PsiElement` type so its parent traversal is compiled against the same relocated IntelliJ PSI API as Kotlin PSI. The filtering test queries rejected member names directly, preventing prefix matching from masking regressions in final/already-overridden filtering.

The provider implementation is kept in `OverrideCompletionProvider.kt`; generated import edits are kept in `OverrideCompletionEditHandler.kt`. `KotlinCompletions.kt` contains only the provider invocation.

The test helper creates a uniquely named source file for every completion request. Reusing a fixed virtual path such as `Main.kt` across multiple calls can return the previously registered PSI file in the test fixture, so later requests may analyze stale source text and resolve the caret against the wrong class. Keep each helper invocation isolated by using a monotonically increasing per-test file name and resolving the matching path.

## Temporary debug logging

The override provider emits structured SLF4J DEBUG messages under the logger name `OverrideCompletionProvider`. Enable this logger at DEBUG when diagnosing a completion request. The trace records:

- request file, caret offset, typed prefix, declaration context/kind, PSI element/range, and incoming item count;
- each context guard and its reason for returning;
- the selected class symbol, body range, and member-scope callable count;
- every member accepted or rejected by member-scope filtering, including modality, origin, owner, and rejection reason;
- per-candidate prefix, declaration-kind, modifier, and rendering decisions;
- generated snippet text, requested imports, and final item/replacement counts.

These logs are diagnostic only and do not change candidate selection or rendering. Advanced edit handlers also compare live PSI text with the current editor document and fail closed when the texts differ, preventing header edits from being calculated against a stale PSI snapshot. The `OverrideCompletionEditHandler` logger also records requested/existing/missing imports and the selected insertion location. Keep potentially verbose per-member messages at DEBUG; remove or reduce them after the failing scenarios have been diagnosed.

## Context resolution

`resolveDeclarationContext` must inspect the resolved `KtElement` itself before walking its parents. For an incomplete identifier directly in a class/object body, the nearest `KtElement` can be the `KtClassBody`; the PSI `parents` sequence starts above that element. Skipping the current element therefore misses the class body and eventually falls through to `KtFile`, classifying valid override positions as `TOP_LEVEL`. The resolver now checks `sequenceOf(element) + element.parents`, while still stopping at an inner `KtBlockExpression` for function-body positions. A regression test verifies both class-body and function-body classifications.

## Candidate filtering

The provider currently:

- accepts functions and properties;
- rejects final members, delegated members, extension members, and members that resolve to the current class rather than an inherited declaration;
- rejects invalid Kotlin identifiers and candidates that do not match the typed prefix;
- avoids suggesting a member whose name is already implemented in the current class;
- handles an incomplete existing `override fun` or `override val/var` name by inserting only the missing name/signature portion;
- avoids offering the override provider from inside a function body or property initializer;
- avoids adding generic type parameters a second time when the user has already started the declaration's type-parameter list.

The Analysis API version used by this project does not expose `isCompanion` on the member symbol type. The provider must not reference that property. The implementation uses the available class/member-scope and symbol metadata instead.

## Generated declarations

### Functions

The renderer preserves relevant declaration modifiers (visibility, `suspend`, `operator`, and `infix`), generic parameters and constraints, parameter names, `vararg`, and non-Unit return types.
Generated snippets escape backticks for snippet transport; tests should parse `insertText` before asserting the resulting Kotlin source text.
Built-in signature types are kept qualified in generated declarations (for example, `kotlin.Int` and `kotlin.String`) to avoid introducing shadowing or import ambiguity; tests should assert the rendered qualified form. Java platform flexible types use their lower bound, and candidates whose nested generic arguments still render with `!` are omitted rather than emitted as invalid Kotlin. The platform-marker check ignores `!` characters inside backtick-quoted identifiers, so legal names such as `` `value!` `` remain eligible.

For a concrete inherited member with one unambiguous class implementation, the body delegates to `super`. The provider first checks `directlyOverriddenSymbols`; when a class member-scope fake override has no direct override entries, it falls back to `fakeOverrideOriginal` to identify the declaration that supplies the inherited implementation. Interface-only, abstract, and ambiguous/multiple implementations are not treated as concrete class implementations. A non-Unit function returns the super-call result. When no safe concrete class implementation is available, the body uses:

```kotlin
TODO("Not yet implemented")
```

### Properties

Properties are rendered with their declared type and accessors. A safe concrete class implementation is delegated to through `super`; otherwise the accessor body uses `TODO("Not yet implemented")`. A mutable property setter delegates only when a non-private inherited setter is available. When completing an existing `override var` over an inherited `val`, the generated declaration still includes the required setter and uses `TODO` because the base property has no setter.

## Imports

Types are initially rendered with qualified names. The provider shortens a qualified classifier only when the short name is unambiguous against file, class, and function type parameters and imports. Supertype traversal resolves Kotlin user-type references and expands resolved typealiases by reading each `KtTypeAlias` right-hand-side reference through `getTypeReference()`. It traverses both Kotlin class/interface declarations and Java `PsiClass` supertypes, collecting nested classifier names throughout the inherited hierarchy. It also checks nested classifiers declared by the insertion class's resolved superclass and interface hierarchy; if one can shadow the imported classifier, the generated type remains fully qualified even when an exact import already exists. It preserves qualified names for default-imported and star-imported types unless an exact explicit import proves the intended binding. `super.` expressions are never processed as types, and generated function type-parameter names participate in collision checks. Required fully-qualified names are attached to the completion item's `OverrideCompletionEditHandler`.

The edit handler:

- skips imports already present explicitly or covered by a matching star import;
- skips imports from the current package;
- inserts missing imports before the first import, after the package directive, or at the beginning of the file;
- returns no edit when no import is required.

When changing import handling, verify both the generated signature and the resulting import edit. In particular, test existing imports, aliases, wildcard imports, same-package types, and short-name collisions before broadening the shortening rules.

## Indentation and snippets

The generated body uses the indentation already present on the completion line. The indentation unit is inferred from existing non-empty lines, with the editor's configured indentation as a fallback; tabs are retained when the file uses tabs.

The editor's `indentationString(spaceCount)` helper uses a default soft-tab representation on the JVM instead of reading `EditorPreferences`. The separate `indentationUnit()` helper returns one default four-space level on the JVM and uses the configured soft-tab or hard-tab unit on Android. This keeps JVM unit tests independent of the Android application preference manager.

Tab indentation in the preferences helpers uses Kotlin's `\t` character and `\t` string escapes. These represent an actual tab character, not a literal backslash followed by `t`.

The inserted text uses snippet format. Kotlin backtick quoting is escaped separately for Sora's snippet parser: literal backticks, dollar signs, and backslashes are escaped while the deliberate final tab stop is preserved. The completion item describes the snippet using the typed prefix, and the generated body includes a final tab stop so the editor can place the caret at the implementation point.

Generated declarations and superclass calls escape hard Kotlin keywords and non-plain identifiers with backticks, including inherited member and parameter names. Existing incomplete function/property declarations only receive candidates of the matching declaration kind. Declaration-context guards are scoped to the nearest class or object, so an enclosing local function or property does not suppress completion inside a nested local class or anonymous object. Generic function type parameters are forwarded explicitly in generated `super` calls. Qualified signature types remain qualified when a same-file classifier or type parameter could shadow their short name. Root-package imports retain a trailing newline. If the live PSI entry is unavailable after accepting a completion, the shared advanced edit handler fails closed instead of calculating edits from a potentially stale analysis snapshot. This protects ordinary Kotlin auto-import and other advanced completion edits from being applied at stale buffer coordinates.

Do not replace this with hard-coded spaces or a fixed indentation width. Keep indentation tests for both nested body indentation and the closing declaration indentation whenever the renderer changes.

## Temporary test-result logging

The failing override completion tests print the full completion result immediately before assertions through `logCompletionItems`. Each record includes the test scenario, candidate count, label, detail, generated snippet (with escaped newlines/tabs for readable CI output), and requested imports. For tests that call `single()`, logging happens before extracting the item so an empty candidate list is visible even when extraction throws. This instrumentation is intended for the next diagnostic test run and can be removed once the remaining mismatches are fixed.

## Tests

Tests live in `OverrideCompletionProviderTest.kt` and currently cover:

- inherited concrete function completion and `super` delegation, including fake-override resolution through `fakeOverrideOriginal`;
- suspend modifier preservation;
- abstract function stubs using `TODO`;
- final and already-overridden member filtering;
- completion inside an incomplete existing override declaration;
- exclusion from function bodies and property initializers;
- inherited property getter/setter generation, including an existing `override var` over a base `val`;
- preservation of four-space and tab indentation;
- collection of required imports for qualified signature types;
- preservation of a fully-qualified type when an existing aliased import occupies the short name;
- escaping of inherited keyword identifiers and punctuation in generated declarations and super calls;
- preserving qualified default-imported and star-imported types when shortening could bind to a shadowing classifier;
- preserving function type-parameter names during signature type shortening;
- forwarding named arguments after a vararg in concrete superclass calls;
- keeping capitalized `super` member receivers out of qualified-type shortening;
- allowing an existing operator override to omit the optional `operator` modifier;
- rejecting completion positions in nested-class constructor defaults outside the class body.

Run the focused test class first, then the Kotlin LSP unit-test task, and finally the repository's normal build checks. A successful compile alone does not replace the focused behavioral tests.

## Known verification note

An earlier compiler diagnostic reported an unresolved `isCompanion` reference. The current branch source contains no such reference. A later Release CI run exposed a separate Kotlin syntax error because the package declaration appeared after the imports. The package declaration must remain the first non-comment declaration in the file, before all imports. Always diagnose compiler output against the exact head SHA used by the workflow.

## Change maintenance

Whenever code in this feature changes, update this document in the same logical change. Also update the completion documentation index if a new document or feature area is introduced. Keep implementation details here aligned with the actual provider, edit handler, and tests. Preserve the repository's Kotlin import ordering and avoid adding unused Analysis API imports.

The renderer only emits a bare identifier when its first character is a letter or underscore and all remaining characters are letters, digits, or underscores. Names beginning with digits are backtick-quoted. Regression tests cover this rule and an exact imported type shadowed by an inherited nested classifier.
