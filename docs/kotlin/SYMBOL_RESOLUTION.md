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
