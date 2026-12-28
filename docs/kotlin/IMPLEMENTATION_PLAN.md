# Kotlin/JVM Indexing Implementation Plan

> For agentic workers, use superpowers:executing-plans for native execution or superpowers:subagent-driven-development for explicitly delegated execution. Track progress with the checkboxes below.

**Goal** — Index Java, Kotlin/JVM and mixed applications offline so a single query can follow a Java controller through a Kotlin service to a Java repository.

**Architecture** — ArchLens discovers approved sources, runs Spoon locally and starts one standby Kotlin JVM on demand. Both frontends register declarations before shared linking. Only the projected graph survives indexing.

**Tech stack** — Java 25, Maven 3.9+, Spoon, Kotlin PSI and the official Kotlin Analysis API 2.5.0, TinkerGraph, GraphSON and stdio MCP. Use Java for the initial worker implementation as demonstrated in M0.

**Spec** — [Feature scope](../KOTLIN_INDEXING.md) · [Architecture](ARCHITECTURE.md) · [Decisions](../adr/README.md) · [Glossary](../../GLOSSARY.md)

**M1–M13 are complete.** M0 established feasibility at `b30eb1e`. Production indexing covers Java and, since M8, Kotlin declarations, dependencies and calls. M1–M10 are sequential release prerequisites. M11–M13 extend the first release. A checked box means the stated evidence exists.

## Global constraints

- Follow [AGENTS.md](../../AGENTS.md). Keep the Java product usable at every milestone. Start each change with a focused failing test, implement the behavior, rerun the test and record the evidence with the change. For characterization tests, capture and review the current behavior first.
- Never run target builds or download project dependencies implicitly. Respect `io/ReadBoundary` for source discovery. Treat explicit classpath entries as separate, narrowly scoped inputs. Keep MQTT Discover read-only and outside automated tests.
- Keep compiler objects inside their frontend. Dispose session state after each job. Keep extraction facts and the registry out of tools, renderers and persistent caches. Query the graph only through `GraphQuery`.
- Preserve existing MCP fields and defaults. Show feature limitations in diagnostics. Require evidence for each confirmed target. Apply [resolution rules](SYMBOL_RESOLUTION.md) consistently to Java and Kotlin.
- Paths below use [production packages](../../src/main/java/dev/dominikbreu/archlens/) and [test packages](../../src/test/java/dev/dominikbreu/archlens/) unless marked as proposed. Apply the [fixture matrix](TEST_STRATEGY.md) and [verification gates](#verification-gates) throughout.

## Review focus

| Failure mode | Required proof |
| --- | --- |
| Java fallback scans an entire Kotlin checkout | M2 guards both Spoon passes and tests excluded roots |
| A reused worker returns facts from another workspace | M6 changes sources and classpath under one PID and rejects stale replies |
| A JVM alias duplicates a component or merges overloads | M4 and M8 compare distinct callers before and after reload |
| A failed refresh hides the last good graph | M9 injects failures at publication boundaries and restarts the server |
| Warm scans save time but keep too much memory idle | M6 measures both processes and M10 enforces resource budgets |

## M0 — feasibility evidence

- [x] Package PSI and semantic analysis together. Resolve Kotlin overloads and a Java call. Preserve unrelated results with a missing target.
- [x] Verify project disposal, global executor termination and host survival. Record classpath collisions and [loader retention](FACTS.md#loader-stress-test).
- [x] Exercise the [standby worker](../../experiments/kotlin-m0/README.md#standby-worker) through 100 alternating scans, source edits, interruption, process death, pipe loss and mixed graph reload.
- [x] Compare fresh and warm worker output on MQTT Discover. [Warm calls averaged 17.95 seconds versus 28.01 seconds fresh](ACCEPTANCE.md#standby-worker-comparison). The small fixture worker held about 382 MiB RSS after two idle seconds.

The experiment accepts trusted source directories and sends a limited set of fixture facts. Its adapter runs outside the production server. The remaining production checks belong to M1, M2, M6, M8, M9 and M10. The prototype's heap cap, framing limits and deadlines are experimental values.

## M1 — freeze the Java baseline

- [x] Add Java characterization cases alongside `ArchitectureExtractorTest` for plain Java, Spring, Quarkus and Java EE. Reuse existing [test projects](../../src/test/resources/testprojects/). Capture expected components, dependencies, entrypoints, calls, workflows and data-flow paths.
- [x] Project and reload each case. Compare normalized graph and MCP results, preserving edge direction, identities and source locations. Run twice to prove deterministic assertions.
- [x] Build the unmodified production JAR. Record revision, environment, startup, artifact size, cold and warm Java indexing time, peak heap and RSS in [compatibility](COMPATIBILITY.md). Define numerical Java regression limits before changing the production path.

Evidence — `JavaBaselineTest`, [measurements, limits and known gaps](COMPATIBILITY.md#m1-java-baseline-on-2026-12-25). Baseline commit `ecdb198`. The full suite passed with 1,045 tests.

**Exit** — Reviewed expectations and repeatable measurements can identify a Java regression. Record the baseline commit for comparisons in M5 and M10.

## M2 — discover and route production sources

- [x] Extend `BuildMetadataServiceTest` with Maven Kotlin, Gradle Kotlin DSL with plugin aliases, mixed roots, standalone sources, empty modules and Java-only fallback. Include Kotlin in Java roots and Java in Kotlin roots.
- [x] Update `build/BuildModule` and Maven, Gradle and unknown-build detectors to list production inputs once per module by extension. Exclude scripts, tests, load tests, generated output and disallowed links. Extend `IndexReadContainmentTest`.
- [x] Guard `scanner/SpoonScanner` and both `pass1Scan` and `pass2Enrichment` in `extractor/ArchitectureExtractor`. Register applications and process resources once even when Java input is empty.

Evidence — `ProductionSourceDiscoveryTest`, `SourceRoutingTest`, `ArchitectureExtractorTracingTest` and `IndexReadContainmentTest`. [MQTT Discover result](ACCEPTANCE.md#m2-discovery). `JavaBaselineTest` is unchanged and the [Java limits](COMPATIBILITY.md#m2-check-against-the-java-limits) hold.

**Exit** — At MQTT Discover revision `2e61ec0`, discover 202 production Kotlin files and exclude 173 other tracked Kotlin files. No Kotlin-only module enters Spoon. No Java-only module requires a Kotlin worker.

## M3 — define the shared extraction contract

- [x] Introduce a Java frontend interface, immutable per-module inputs and plain declaration, reference and diagnostic records under a proposed `extractor/frontend/` package. Include language, module visibility, relative locations, fingerprints, settings and explicit classpath inputs.
- [x] Build a workspace-scoped symbol registry for types, callables, properties and aliases. Register all successful declarations before linking. Keep failed units separate. Check existing `extractor/sourcefacts/` responsibilities before adding parallel representations.
- [x] Test serialization round trips, reversed discovery order, identical names in different modules, missing modules and cleanup after an exception.

Evidence — `FrontendContractTest`, `SymbolRegistryTest`, `ExtractionSessionTest` and `FrontendModulesTest`. [Contract and its limits](ARCHITECTURE.md#frontend-contract). Production indexing does not use it before M5.

**Exit** — Two fixture frontends can exchange facts without compiler types. Swapping registration order leaves results unchanged. No registry is retained after projection.

## M4 — preserve identity through the graph

- [x] Define canonical callable identities from module, owner, name, receiver and signature. Keep source locations separate from identity. Map JVM aliases to the same declaration and preserve collisions as ambiguous.
- [x] Update `model/CallEdge`, `cache/GraphProjector` and `cache/GraphQuery` together. Retain readable method names and add typed identity lookups. Test constructors, overloaded methods, extensions and separate call sites.
- [x] Update `cache/ModelCache` compatibility checks and `ModelCacheSchemaVersionTest`. Detect incompatible v1 data and report that reindexing is required. Test new GraphSON round trips.

Evidence — `CallableIdTest`, `OverloadIdentityTest`, `CallableIdentityGraphTest` and `ModelCacheSchemaVersionTest`. [Identity format](ARCHITECTURE.md#callable-identity) and [reviewed baseline changes](COMPATIBILITY.md#m4-changes-to-the-java-baseline).

**Exit** — Caller queries distinguish overloads before and after reload. An alias never produces a second target. Existing simple-name queries remain usable.

## M5 — migrate Spoon behind the contract

- [x] Adapt Java declaration extraction first, then dependency and call evidence in `DependencyExtractor` and `CallGraphExtractor`. Preserve source locations, parameter mappings, receiver evidence and existing workflow inputs.
- [x] Compare every M1 case after each migration. Document intentional corrections with focused tests. Verify module registration, resource processing and Java-only startup.

Evidence — `JavaFrontendTest`, `CrossModuleIdentityTest`, `SourceRoutingTest` and `JavaBaselineTest`. One reviewed baseline change identifies the cross-module call in `multimodule-sample`. [Division of work](ARCHITECTURE.md#java-behind-the-contract) and [limits check](COMPATIBILITY.md#m5-check-against-the-java-limits).

**Exit** — All Java characterization checks pass or have an explicitly reviewed correction. No Kotlin process is started.

## M6 — ship the worker boundary and Kotlin declarations

- [x] Package a separate worker artifact into the standard JAR via the Maven build. Keep compiler dependencies off the server classpath. Test the actual packaged server from an isolated working directory without experiment scripts.
- [x] Add a server-owned client with one lazy process, a version handshake, one active job, bounded frames, request IDs and deadlines. Keep worker traffic separate from MCP stdout. Send approved file lists, module visibility and settings. Replace tab-separated fixture rows with the M3 records.
- [x] Give the worker one runtime and fresh project state per job. Support source-only and explicitly supplied dependencies. Dispose sessions on every exit. On cancellation request cleanup, retire an unresponsive worker and discard incomplete replies. Close global services and reap the child on shutdown or pipe loss.
- [x] Extract named types, file owners, companions, constructors, properties, functions and nested callable identities using [language semantics](LANGUAGE_SEMANTICS.md). Discover all valid production mains. Use applicable build metadata to mark a primary main.
- [x] Run Kotlin A → mixed B → Java-only → edited A, including removed files, identical qualified names and changed classpaths. Check one PID across healthy Kotlin jobs, zero launches on a fresh Java-only server and clean recovery after invalid frames, timeout, cancellation and parent loss.
- [x] Measure 100 production jobs, idle RSS, peak combined parent and child RSS, retained heap, thread counts, startup and concurrent-server cost. Set performance budgets and record the idle eviction or recycling policy before release testing. Keep forced GC out of latency runs.

**Exit** — Normal `index_workspace` discovers Kotlin declarations in the packaged JAR. Source locations, primary and alternate mains, updated declarations and workspace isolation survive graph reload.

## M7 — extract properties and dependencies

- [x] Preserve property ownership, constructor origin, storage, mutability, delegation, accessors and read/write evidence. Distinguish constructor, property, parameter, instantiation and invocation origins.
- [x] Represent proven external types separately from workspace components. Expose dependencies through typed graph queries and allow external types to be filtered from diagrams.
- [x] Test `SubscriptionManager` with and without a classpath supplying `CoroutineScope`. Preserve the workspace dependency on `ConnectionManager` in both cases.

**Exit** — No inferred execution from a type reference, fabricated external component from an unresolved name or duplicate component for a companion.

## M8 — link across languages

- [x] Resolve direct and constructor calls in both directions. Cover inferred types, default arguments, extension receivers, accessors, `@JvmName`, `@JvmStatic`, file facades and overloads.
- [x] Preserve resolved, inferred, ambiguous and unresolved evidence. Traverse confirmed targets by default. Allow inferred relationships by explicit request. Distinguish an interface call from runtime dispatch.
- [x] Build the equivalent Java, Kotlin and mixed fixtures in [test strategy](TEST_STRATEGY.md). Check Java → Kotlin → Java and Java → top-level Kotlin paths in queries and diagrams after restart.

**Exit** — Equivalent applications yield the expected directed edges. Duplicate names, missing libraries and callback registration produce no false confirmed paths.

## M9 — publish safely and report coverage

- [x] Stage, validate and atomically persist candidates before activation. Replace early clearing in `IndexWorkspaceTool` and direct overwrite in `ModelCache`. Retain the latest complete and latest usable partial snapshot per workspace.
- [x] Implement the [snapshot selection contract](INDEXING_LIFECYCLE.md). Return attempted and active IDs. Verify complete → partial → partial → complete across restarts. On failure or cancellation, preserve the prior state.
- [x] Persist per-module and per-language coverage, timings, frontend versions, classpath availability and resolution counts. Add `get_index_diagnostics` through `GraphQuery`. Extend existing MCP schemas additively. Support language filters and progress notifications without truncating mixed paths.
- [x] Inject malformed files, worker loss, interrupted writes, stale replies and cancellation at each stage. Verify module-level recovery and explicit selection of a retained snapshot without changing the default.

Evidence — `SnapshotPublicationTest`, `IndexCoverageTest`, `ToolCallsTest`, `KotlinWorkerTest` and `PackagedKotlinIT`. [How it works](INDEXING_LIFECYCLE.md#implementation).

**Exit** — Readers see only intact graphs. Unresolved references alone never mark a fully processed workspace partial. Failed production inputs remain visible through diagnostics.

## M10 — first release gate

- [x] Run the [test matrix](TEST_STRATEGY.md) and [live acceptance procedure](ACCEPTANCE.md) against the packaged server. Exercise existing and new MCP clients. Verify diagrams, graph reload and mixed queries through the normal tool path.
- [x] Record tested Kotlin language versions, JVM targets, build layouts and classpath combinations. Compare Java results with M1 and resource measurements with M6. Measure MQTT Discover on the Windows mount and Linux-local storage separately.
- [x] Update shipped documentation, known limitations and the capability matrix. Record failures and residual risks with revision and reproduction steps.

Evidence — `PackagedCompatibilityIT`, [tested combinations and budgets](COMPATIBILITY.md#m10-tested-combinations), [live run and residual risks](ACCEPTANCE.md#m10-release-gate).

**Gate passed on 2026-12-27.** The worker exceeded some M6 budgets, because it now resolves function bodies. The maintainer accepted [new budgets](COMPATIBILITY.md#m10-check-against-the-worker-budgets) as the edge of what is acceptable.

**Release only when** all M1–M10 checks pass, measured budgets are met and the normal distribution works independently of the experiment. No production support claim follows from M0 alone.

## After the first release

The [worker budgets](COMPATIBILITY.md#m10-check-against-the-worker-budgets) are a ceiling. M11–M13 add analysis to every job, so measure each with `scripts/benchmark-kotlin-indexing.py` and win back time or memory where it would exceed them.

- [x] **M11 — Object and data flow.** Extend `extractor/objectflow/` and `DataFlowTracer` for receivers, scope functions and delegates. Assert expected sources and sinks and absence of unrelated flows.
- [x] **M12 — Asynchronous execution.** Distinguish launch, suspension, registration, callback execution, Flow and StateFlow. Test workflow continuation across pipeline, use-case and runtime views. Registration alone must never imply immediate delivery. Only the JDK, the Kotlin standard library and coroutines are known by name. What other libraries do with a function counts as registration.
- [x] **M13 — Framework detectors.** Add Compose UI extraction. Verify UI entrypoints against fixtures and the read-only checkout. HiveMQ was dropped: it is a library, not a framework.

Incremental indexing, automatic dependency discovery, build-assisted indexing, custom Gradle source sets, Android-specific semantics and non-JVM targets remain outside the first release.

## Verification gates

Run the focused tests for the changed area first. The first discovery check is `mvn -Dtest=BuildMetadataServiceTest,IndexReadContainmentTest test`. Run the full suite for MCP changes and verification at completed integration milestones and release.

```sh
mvn test
mvn verify
python3 scripts/check-public-javadoc.py --base HEAD
python3 scripts/check-public-javadoc.py --base main --head HEAD
```

Run the first Javadoc check before each Java commit and the second before branch completion. Keep Spotless and SpotBugs enabled. Use the actual base branch if it changes. Follow the mandatory sequential MCP handshake in [AGENTS.md](../../AGENTS.md).

Update [architecture](../ARCHITECTURE.md) for package responsibility changes and [tools](../TOOLS.md) for MCP changes. For graph labels, workflow semantics and data flow, apply the linked repository rules for typed records, reachability, catalogs, tests and [llms.txt](../../llms.txt). Record the command, outcome, revision and remaining limits for each milestone.
