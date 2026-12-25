# Kotlin/JVM indexing in ArchLens

## Agreed scope

Kotlin/JVM support aims for parity with Java across entrypoints, dependencies, call graphs, data flow, workflow traversal and impact analysis. Releases can deliver subsets of these capabilities. MQTT Discover is a real-world acceptance project. Compose and HiveMQ are framework extensions, and the core analysis must also serve backend applications.

- Treat a mixed Java/Kotlin module as one application in one graph. A query must eventually follow a Java controller through a Kotlin service to a Java repository without requiring users to join results.
- Support standalone Kotlin/JVM source trees as well as Maven and Gradle projects. Defer Multiplatform, Android-specific build semantics, Kotlin/Native, Kotlin/JS and arbitrary custom Gradle source sets.
- Follow the [offline indexing decision](adr/0001-offline-source-indexing.md). Missing dependencies should still allow useful partial results.
- Report [analysis coverage](../GLOSSARY.md), failures and unresolved references through MCP. Distinguish inferred relationships from confirmed ones. If three implementations could receive a call, never present an arbitrary choice as confirmed. Apply the same reporting principles to Java over time.

## First release

The first release covers discovery, declarations with source locations, production main entrypoints, constructor and property dependencies, basic method and constructor calls, bidirectional Java/Kotlin linking, diagrams and MCP coverage reporting. M10 is the first release gate. Advanced object and data flow, coroutine semantics, Compose and HiveMQ follow later.

Acceptance requires a mixed-language fixture where a Java controller calls a Kotlin service that calls a Java repository. Verify the complete path and diagram, distinguish overloads and include a Java call to a Kotlin top-level function. Keep Java-only regression coverage.

Isolate frontend failures by module. If one Kotlin module fails, retain valid results from unaffected modules and identify the failure in MCP. Distinguish complete, partial and failed indexing.

## Start here

Design decisions through Q53 are recorded. **M0 is in progress.** The [isolated probe](../experiments/kotlin-m0/README.md) exercises PSI and the Analysis API together. The [standby Kotlin JVM](kotlin/ARCHITECTURE.md#standby-kotlin-jvm) passed its [first benchmarks](kotlin/ACCEPTANCE.md#standby-worker-comparison). Review [measurements and shutdown limitations](kotlin/COMPATIBILITY.md) before embedding it. Keep MQTT Discover read-only. The [worker scan](kotlin/ACCEPTANCE.md#m0-worker-only) covers production Kotlin sources only. A three-mode integration test passed the mixed graph and MCP experiment.

| Document | Use it to |
| --- | --- |
| [Evidence register](kotlin/FACTS.md) | Check source observations, revisions and measurement provenance |
| [Decision records](adr/README.md) | Review alternatives, consequences and verification for each architectural decision |
| [Implementation plan](kotlin/IMPLEMENTATION_PLAN.md) | Follow M0–M13 and check each exit condition |
| [Architecture](kotlin/ARCHITECTURE.md) | Locate frontend, registry and graph boundaries |
| [Language semantics](kotlin/LANGUAGE_SEMANTICS.md) | Map Kotlin constructs to architectural evidence |
| [Symbol resolution](kotlin/SYMBOL_RESOLUTION.md) | Distinguish aliases, overloads and uncertain targets |
| [Indexing lifecycle](kotlin/INDEXING_LIFECYCLE.md) | Review publication, diagnostics and recovery |
| [Test strategy](kotlin/TEST_STRATEGY.md) | Build fixtures and verify each milestone |
| [Compatibility](kotlin/COMPATIBILITY.md) | Track supported environments and capabilities |
| [Acceptance](kotlin/ACCEPTANCE.md) | Reproduce and compare live results |

## Decisions still to validate

M0 establishes dependency versions, packaging viability, frontend implementation language and performance budgets. M9 verifies the agreed [snapshot and coverage rules](kotlin/INDEXING_LIFECYCLE.md). Keep current tool documentation aligned with shipped behavior as implementation proceeds.
