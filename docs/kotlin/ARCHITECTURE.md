# JVM extraction architecture

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

Use [Kotlin PSI and the Kotlin Analysis API together](../adr/0002-kotlin-frontend.md) from the first prototype. PSI supplies structure and locations. Semantic resolution uses the Analysis API. Missing dependencies may limit resolution, but useful source facts should survive.

Keep Spoon and Kotlin compiler objects inside their frontends. Both register declarations before [shared JVM linking](../adr/0003-shared-jvm-linking.md) resolves relationships across languages. Keep shared contracts and core code in Java. Kotlin is an option inside the isolated frontend if M0 shows a meaningful integration benefit.

Both frontends contribute to the extraction-side `ArchitectureModel`. Reuse `GraphProjector`, TinkerGraph and `GraphQuery`. Tools and renderers read only through the existing graph boundary.

## Frontend lifecycle and registration

Define a language-neutral frontend contract in Java. Implement only Java and Kotlin for now. Keep serializable results independent of compiler sessions. The proposed Kotlin frontend delegates analysis to a [standby JVM](#standby-kotlin-jvm).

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

## Standby Kotlin JVM

[ADR 0006](../adr/0006-kotlin-runtime-lifecycle.md) proposes one lazy child process per ArchLens server. Keep the worker JAR inside the distribution with a private classpath. The server owns the process and extracts the nested JAR once for reuse. The worker owns one Kotlin runtime and processes one job at a time.

| Input | Behavior |
| --- | --- |
| Java-only workspace, build scripts only or Kotlin confined to tests | No worker request. An existing worker remains idle |
| Kotlin-only workspace | Submit one job covering production Kotlin modules. Skip Spoon |
| Mixed workspace | Submit one job with Kotlin modules and visible Java sources for resolution. Spoon owns Java extraction |
| Reindex or switch workspaces | Reuse the healthy process. Rebuild analysis sessions from current inputs |
| Graph queries and rendering | Read through GraphQuery without waking the worker |

### Lifecycle

1. **Stopped.** Discover production sources and validate paths in ArchLens. Start the worker only when a job needs Kotlin. Overlap startup with independent Java scanning when possible.
2. **Starting.** Require a versioned readiness handshake within a deadline. Use a private channel with bounded frames and request IDs. Reserve stderr for logs and keep MCP stdout separate.
3. **Busy.** Send a complete job description including approved files, module visibility, language settings and classpath. Create fresh project state. Stage returned declarations, callable signatures, relationships and diagnostics in the parent. Register both languages before linking.
4. **Standby.** Dispose project sessions in a finally block before acknowledging completion. Release job references and discard workspace-specific caches. Retain the JVM, loaded compiler classes and JIT optimizations. Keep it alive until server shutdown by default for the prototype. Measure idle memory before choosing an eviction policy.
5. **Stopping.** Stop accepting jobs, cancel or finish active work, close sessions, dispose global services once and wait for exit. Bound the wait and terminate an unresponsive child. The worker must also exit on parent loss or channel EOF, including while busy. Clean up the extracted JAR after exit.

On cancellation, discard the candidate and wait for cleanup acknowledgement. On timeout, crash, protocol corruption or failed cleanup, discard unfinished worker output and retire the process. Preserve the active graph according to the [publication policy](INDEXING_LIFECYCLE.md). Report affected modules. Start a fresh worker on the next Kotlin job. Never merge late replies from an earlier request.
