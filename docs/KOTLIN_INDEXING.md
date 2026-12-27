# Kotlin/JVM indexing in ArchLens

## Agreed scope

Kotlin/JVM support aims for parity with Java across entrypoints, dependencies, call graphs, data flow, workflow traversal and impact analysis. Releases can deliver subsets of these capabilities. MQTT Discover is a real-world acceptance project. Compose is a framework extension, and the core analysis must also serve backend applications.

- Treat a mixed Java/Kotlin module as one application in one graph. A query must eventually follow a Java controller through a Kotlin service to a Java repository without requiring users to join results.
- Support standalone Kotlin/JVM source trees as well as Maven and Gradle projects. Defer Multiplatform, Android-specific build semantics, Kotlin/Native, Kotlin/JS and arbitrary custom Gradle source sets.
- Follow the [offline indexing decision](adr/0001-offline-source-indexing.md). Missing dependencies should still allow useful partial results.
- Report [analysis coverage](../GLOSSARY.md), failures and unresolved references through MCP. Distinguish inferred relationships from confirmed ones. If three implementations could receive a call, never present an arbitrary choice as confirmed. Apply the same reporting principles to Java over time.

## First release

The first release covers discovery, declarations with source locations, production main entrypoints, constructor and property dependencies, basic method and constructor calls, bidirectional Java/Kotlin linking, diagrams and MCP coverage reporting. M10 is the first release gate. Advanced object and data flow, execution semantics and Compose follow later.

Acceptance requires a mixed-language fixture where a Java controller calls a Kotlin service that calls a Java repository. Verify the complete path and diagram, distinguish overloads and include a Java call to a Kotlin top-level function. Keep Java-only regression coverage.

Isolate frontend failures by module. If one Kotlin module fails, retain valid results from unaffected modules and identify the failure in MCP. Distinguish complete, partial and failed indexing.

## Start here

**[M1–M13 are implemented; see the implementation plan](kotlin/IMPLEMENTATION_PLAN.md).** M1 froze Java behavior and performance. M2 discovers production Kotlin files and keeps them away from Spoon. M3 defines the contract both frontends will share. M4 distinguishes overloads throughout the graph. M5 resolves Java through shared declarations. M6 ships the worker and extracts Kotlin components and main functions. M7 adds Kotlin dependencies and proven library types. M8 links calls across both languages. M0 established feasibility with the [isolated probe](../experiments/kotlin-m0/README.md). The selected design uses [one standby JVM per server](kotlin/ARCHITECTURE.md#standby-kotlin-jvm). M9 publishes snapshots safely and reports coverage. M10 tested the release and set the [current worker budgets](kotlin/COMPATIBILITY.md#m10-check-against-the-worker-budgets). M11 follows values through Kotlin code. M12 tells calls apart from functions that are only handed on. M13 finds Compose UI entrypoints. Ordinary libraries are [not known by name](kotlin/LANGUAGE_SEMANTICS.md#nested-callables-and-execution).

The [worker benchmarks](kotlin/ACCEPTANCE.md#standby-worker-comparison) measure extraction only. Keep MQTT Discover read-only. Use the independent fixtures for automated regression tests.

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

## Production validation

M1 established the [Java regression limits](kotlin/COMPATIBILITY.md#m1-java-baseline-on-2026-12-25). M6 set the first [worker budgets and the idle policy](kotlin/COMPATIBILITY.md#m6-worker-budgets). M9 verified [snapshot and coverage rules](kotlin/INDEXING_LIFECYCLE.md). M10 checked [packaged end-to-end results](kotlin/ACCEPTANCE.md#m10-release-gate).
