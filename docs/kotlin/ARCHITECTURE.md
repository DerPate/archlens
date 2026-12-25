# JVM extraction architecture

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

Use [Kotlin PSI and the Kotlin Analysis API together](../adr/0002-kotlin-frontend.md) from the first prototype. PSI supplies structure and locations. Semantic resolution uses the Analysis API. Missing dependencies may limit resolution, but useful source facts should survive.

Keep Spoon and Kotlin compiler objects inside their frontends. Both register declarations before [shared JVM linking](../adr/0003-shared-jvm-linking.md) resolves relationships across languages. Keep shared contracts and core code in Java. Kotlin is an option inside the isolated frontend if M0 shows a meaningful integration benefit.

Both frontends contribute to the extraction-side `ArchitectureModel`. Reuse `GraphProjector`, TinkerGraph and `GraphQuery`. Tools and renderers read only through the existing graph boundary.

## Frontend lifecycle and registration

Define a language-neutral frontend contract in Java. Implement only Java and Kotlin for now. Run in-process initially, with an explicit close operation and serializable extraction results independent of compiler sessions. M0 must test dependency compatibility and memory behavior before committing to in-process deployment. Keep the option of a worker JVM open.

## Data flow

1. Discover production files once per module. Keep resource processing and application registration shared.
2. Collect declarations from all frontends before resolving cross-module and cross-language references. Carry module visibility into [symbol resolution](SYMBOL_RESOLUTION.md).
3. Link plain extraction facts into the shared model. Preserve diagnostics for failed units and close frontend resources on every exit.
4. Project the candidate through the existing indexing writer. [Publish](INDEXING_LIFECYCLE.md) the graph and discard extraction state.

## Java migration and persistence

Capture Java-only characterization tests before shared changes. Migrate Java registration and callable identity incrementally behind the shared contract before integrating the production Kotlin frontend. Compare Java results at each step and document intentional correctness changes.

Check persisted graph schema compatibility explicitly. Invalidate incompatible disposable caches and tell the caller to reindex. Test this against the existing `architecture-graph.v1.graphson` format.

## Distribution and performance

Ship one `archlens.jar` with lazy Kotlin initialization, subject to M0 packaging and resource checks. Start with full indexing. Design deterministic identities, source fingerprints, module boundaries and dependency tracking for later incremental updates. Keep the graph as the sole persisted architecture representation.

## M0 recommendation pending decision

[Lifecycle and dependency findings](FACTS.md#m0-integration-observations-2026-12-25) favor an isolated Kotlin worker packaged inside the standard JAR. The experiment demonstrates graph interoperability with a fixture-only adapter. ADR 0002 remains the original in-process starting point.

For the next prototype, start one worker per indexing run only when Kotlin inputs exist. Amortize startup across modules, isolate each analysis session and close the worker on completion or cancellation. Keep discovery and allowed-path checks in ArchLens and send only approved files, module visibility and classpath inputs. Replace fixture rows with versioned, bounded records carrying source locations, callable signatures, resolution status and diagnostics. Merge validated facts before shared linking. Test malformed output, timeouts, worker death and Java-only startup.

This adds JVM startup, temporary storage and concurrent memory costs. Compare those costs against Java-only indexing and an in-process build with compatible dependencies before adopting the worker for production.
