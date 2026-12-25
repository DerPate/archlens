# ADR 0004 — Identify callables by source declaration

**Status** Accepted for the Kotlin indexing design

[Decision index](README.md) · [Supporting evidence](../kotlin/FACTS.md)

## Context

The existing caller lookup compares component and method names (F3). Two overloads such as publish(String) and publish(ByteArray) can therefore match the same query. Kotlin also lets a Java caller reach a top-level function through a generated file facade.

## Decision

Use one canonical source identity per declaration. Include ownership, overload signature and extension receiver where applicable. Keep JVM aliases for interoperability. A top-level function belongs to its source file. Resolve alias collisions explicitly and preserve ambiguity when evidence is insufficient.

## Alternatives considered

- Keep component and simple name as the key. This preserves current query shapes but cannot distinguish overloads.
- Use only JVM names and descriptors. This separates bytecode signatures but exposes generated owners and can split one source declaration across generated entrypoints.

## Consequences

Java extraction, graph projection, persistence and traversal must migrate together. Preserve readable names and distinguish call-site locations from declaration identity. Invalidate incompatible caches with a reindexing message.

## Verification

Call a Kotlin top-level function from Java and Kotlin and verify a single target. Query each overload independently after graph reload. Exercise extensions, accessors, companions, default arguments and suspend declarations using the [identity checks](../kotlin/SYMBOL_RESOLUTION.md).
