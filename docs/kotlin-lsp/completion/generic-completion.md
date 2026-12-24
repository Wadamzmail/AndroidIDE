# Generic completion

Generic completion handles Kotlin expressions that use the double-colon (`::`) operator.

## Supported expressions

- Class-literal keyword completion: typing `Type::cl` offers `class`, producing `Type::class`.
- Bound callable references: `instance::member` offers callable members of the receiver type.
- Unbound callable references: `Type::member` offers instance members declared by the referenced class.
- Function references insert the callable name without `()`; property references insert the property name.

After a class literal is completed, ordinary member completion handles the resulting `KClass` expression, including JVM interop members such as `Type::class.java`.

## Design

`GenericCompletionProvider.kt` owns double-colon completion and is invoked before ordinary scope/member completion. It uses Kotlin PSI to identify the callable-reference receiver and the Analysis API to inspect its resolved class or expression type. The existing member-symbol collection is reused for bound receivers.

Unbound top-level references (`::function`) are left to ordinary scope completion. The provider does not replace normal dot completion, import completion, or named-argument completion.

## Tests

`GenericCompletionProviderTest.kt` covers class-literal keyword completion, bound function/property references, unbound member references, and receiver filtering.

## Current limitations

- Callable-reference candidates are limited to members visible through the receiver's member scope; contextual and extension callable references are not synthesized separately.
- Expected-type-based filtering and overload disambiguation remain future work.

