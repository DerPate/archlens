# ADR 0003 — Share declaration registration and JVM linking

**Status** Accepted for the Kotlin indexing design

[Decision index](README.md) · [Supporting evidence](../kotlin/FACTS.md)

## Context

A Java controller can call a Kotlin service that calls a Java repository. Both directions must work regardless of source discovery order. The current Java passes can rebuild a Spoon model during enrichment (F2), so adding a Kotlin discovery step alone cannot support the complete path.

## Decision

Keep language-specific analysis in separate frontends. Register types, callables, properties, owners and aliases across modules before shared linking. Respect module visibility. Project the resulting architecture once, then discard the registry and compiler state.

## Alternatives considered

- Resolve each language independently. This duplicates cross-language rules and leaves results sensitive to registration order.
- Normalize every syntax tree into a universal representation. This requires rebuilding language semantics beyond what architectural queries need.

## Consequences

Both frontends must agree on [identity](0004-source-callable-identity.md) and evidence contracts. Java migration needs characterization tests before shared changes. Tools and renderers continue to query the graph through GraphQuery.

## Verification

Reverse discovery order and compare the mixed path with equivalent Java and Kotlin fixtures before and after graph reload. Check that the diagram includes both language crossings. See the [fixture strategy](../kotlin/TEST_STRATEGY.md).
