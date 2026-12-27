# Symbol resolution and callable identity

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

Register types, callables and properties in a shared extraction-time symbol registry. Record stable identities, ownership, signatures, source locations and aliases. Resolve references against the full registry before discarding it after indexing. Keep the registry out of runtime queries.

Use source-level callable identities with JVM aliases. Exercise overloads, constructors, extension receivers, suspend functions, default arguments, property accessors, companions, top-level functions, `@JvmName` and `@JvmStatic`. A Java alias and a Kotlin call to the same declaration must converge on one target.

## Resolution and classpath

| Reference status | Evidence | Default traversal |
| --- | --- | --- |
| `RESOLVED` | Semantic evidence establishes the target | Include |
| `INFERRED` | Indirect evidence supports a tentative target | Opt-in only |
| `AMBIGUOUS` | Multiple plausible targets remain | Exclude |
| `UNRESOLVED` | No reliable target identified | Exclude |

Preserve resolution evidence on references and relationships. A declared interface target can be resolved while runtime dispatch remains ambiguous. Apply the same distinctions to Java as it migrates.

The first release accepts workspace sources and platform types alone or an explicit user-supplied classpath. Design for later local dependency discovery and explicitly authorised build integration. Never silently run builds or download project dependencies.

Use a shared callable identity for Java and Kotlin that distinguishes overloads, constructors and extension receivers. Preserve readable names and existing MCP compatibility where possible. Group top-level functions under their source file, such as `app.logging.Logging.kt`. Resolve Java references through JVM facade names such as `app.logging.LoggingKt` to the same declarations. Test that overloads remain distinct through graph projection and traversal.

## Identity checks

Follow [source-level callable identity](../adr/0004-source-callable-identity.md). Test distinct declarations with identical simple names in different modules, packages and owners. Preserve overload signatures through graph serialization and caller queries. An alias collision must never select the first registered declaration. Reordering source discovery must leave results unchanged.

Keep a call site's location separate from the target identity. Two calls to the same overload at different locations supply distinct evidence. When an interface method resolves but its implementation is unknown, record the interface call without inventing a concrete dispatch edge.

## Reference extraction

Implemented in M7. The worker reads a project's files twice: first it records every declaration, then what each one uses, so that a target gets the name it was declared with. Each use has a [kind](../../src/main/java/dev/dominikbreu/archlens/extractor/frontend/ReferenceKind.java) and a status.

- The compiler's answer is `RESOLVED`. A call that does not fit its only candidate is `INFERRED`, and one with several candidates is `AMBIGUOUS` and names no target. An unknown type keeps its imported name.
- Initializers, `init` blocks and superclass arguments belong to the constructors that run them. Accessor bodies belong to the accessor.
- A lambda passed to an inline function runs in place and belongs to the function around it. Any other lambda is a callable of its own without a call to it, because registering it does not run it. `noinline` and `crossinline` parameters count as registration.
- Uses of the JDK and the Kotlin standard library are counted but not reported one by one.
- A property that only computes its value has no `STORED` trait. Property traits are extraction facts and are not part of the graph.

## Calls

Implemented in M8.

- Code behind a property is a callable of its own, `<get-x>` or `<set-x>`. This covers written accessors and delegates. Using a property that only stores its value is a dependency and no call.
- A reference with a resolved target becomes a confirmed call, one with an inferred target an inferred call. Ambiguous and unresolved references only count.
- Members the compiler generates, such as `copy`, lead to their class without a callable identity.
- A call from Kotlin to an interface is confirmed up to the interface. The step to a sole implementation is inferred, since anonymous implementations and other modules may exist. Since M11, two to five implementations are ambiguous targets. No analysis follows either. A class that only delegates to another implementation does not count as one.
- Java code is matched by the names the JVM sees. If several overloads fit, because Spoon does not know the argument types, the call is ambiguous. In a Java lambda or anonymous class it is inferred.
- Calls between two Java types keep the behavior of M1. A Java call to a field still counts as confirmed inside a lambda, and a sole Java implementation still counts as the target of an interface call.
