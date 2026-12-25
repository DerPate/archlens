# ADR 0002 — Use Kotlin PSI and the Analysis API together

**Status** Accepted for the Kotlin indexing design

[Decision index](README.md) · [Supporting evidence](../kotlin/FACTS.md)

## Context

The first release needs source locations, inferred types, overload resolution and Java interoperability. Building the shared identity model around syntax alone risks a second foundational migration when semantic evidence becomes available. The current two-pass extractor already assumes a language-specific model in both passes (F2).

## Decision

Use PSI for syntax and locations and the Kotlin Analysis API for semantic evidence from M0 onward. Keep compiler sessions inside a lazily initialized frontend. The original in-process packaging choice is superseded by [ADR 0006](0006-kotlin-runtime-lifecycle.md). Close project sessions after each job.

## Alternatives considered

- Introduce PSI alone and add semantic resolution later. This postpones the hardest compatibility and identity questions until downstream code depends on earlier assumptions.
- Start with a worker JVM. This improves isolation but adds distribution and communication costs before memory behavior is measured.

## Consequences

Packaging and disposal become early integration risks. Export serializable facts so a worker remains possible. Keep shared contracts in Java and decide the isolated frontend language from prototype evidence.

## Verification

Run the [M0 prototype](../kotlin/IMPLEMENTATION_PLAN.md) on Java 25 through the shaded JAR. Measure repeated runs, check overloads and missing dependencies, and verify that Java-only indexing avoids Kotlin initialization. Revisit process isolation if the measured limits cannot be met.
