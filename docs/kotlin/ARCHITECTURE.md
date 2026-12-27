# JVM extraction architecture

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

Use [Kotlin PSI and the Kotlin Analysis API together](../adr/0002-kotlin-frontend.md) from the first prototype. PSI supplies structure and locations. Semantic resolution uses the Analysis API. Missing dependencies may limit resolution, but useful source facts should survive.

Keep Spoon and Kotlin compiler objects inside their frontends. Both register declarations before [shared JVM linking](../adr/0003-shared-jvm-linking.md) resolves relationships across languages. Keep shared contracts and core code in Java. Use Java for the initial isolated worker, as in the M0 experiment.

Both frontends contribute to the extraction-side `ArchitectureModel`. Reuse `GraphProjector`, TinkerGraph and `GraphQuery`. Tools and renderers read only through the existing graph boundary.

## Frontend lifecycle and registration

Define a language-neutral frontend contract in Java. Implement only Java and Kotlin for now. Keep serializable results independent of compiler sessions. The Kotlin frontend delegates analysis to a [standby JVM](#standby-kotlin-jvm).

### Frontend contract

Implemented in M3 as [extractor/frontend](../../src/main/java/dev/dominikbreu/archlens/extractor/frontend/package-info.java). Production indexing registers Java through it since M5.

- `FrontendModule` is the immutable input: approved files with language, relative path and SHA-256, visible modules, explicit classpath and compiler settings. `ModuleFacts` is the output: declarations, references, failed files and diagnostics. Both consist of records, enums, strings, numbers and lists only.
- `SymbolKey` names declarations, their JVM aliases and reference targets alike. It includes parameter types and receiver and excludes locations. A module id and a key identify a declaration. [Callable identity](#callable-identity) defines the form used in the graph.
- `SymbolRegistry` is built from all facts at once, so linking cannot start early. A module's own declaration hides visible ones, as on a compiler classpath. Several matches stay ambiguous, in an order independent of discovery. Resolution by name without a signature belongs to M8.
- `ExtractionSession` skips frontends without sources, closes frontends before linking and the registry after it, on success and failure. A frontend exception fails that language's modules only.

Two inputs are approximations. Build files are not searched for module dependencies, so each module sees all others of its project. This can make a reference ambiguous. Of the compiler settings only the Kotlin language version is read from the build. The worker analyzes modules that see each other as one Kotlin module, because its API requires dependencies without cycles.

`extractor/sourcefacts` remains internal to the Java analysis. It stores method bodies as text and finds types by qualified name alone, which cannot separate equal names in different modules.

### Java behind the contract

- `JavaFrontend` turns Spoon models into type, method, constructor and field facts. Every index run registers them for all modules before dependencies and calls are linked.
- `DependencyExtractor` and `CallGraphExtractor` resolve type names and call targets through `WorkspaceSymbols`, a view of the registry. Calls into another module of the project now carry the overload. Names given by another language, such as a file facade, resolve to the component that declares them.
- Spoon models outlive the frontend. Framework detection, object flow, parameter mappings and branch evidence still read them directly while linking and record their results in the model as before. They are not expressed as `SymbolReference` facts. M8 adds the references that cross languages.
- Calls between separately indexed projects keep their edge but have no `toCallable`, because projects are not visible to each other.

### Callable identity

Implemented in M4 as [CallableId](../../src/main/java/dev/dominikbreu/archlens/model/ids/CallableId.java), for example `shop|com.example.Pricing#price(java.lang.String)` or, for an extension, `shop|app.Text.kt#(kotlin.String).shout()`.

- The parts are application name, owner, receiver, name and erased parameter types. Constructors are named `<init>`. Delimiters inside names are escaped. Locations and return types are left out.
- `Symbol.callable` derives the identity from the declaration, never from the name used at a call, so aliases cannot create a second target.
- `CALLS` edges carry `fromCallable` and `toCallable`, entrypoints `callable`. `GraphQuery.callersOf`, `calleesOf` and `callables` look them up exactly.
- Data-flow, runtime-flow and use-case traversal compare identities where both sides are known and names otherwise. An unidentified call therefore still reaches every overload, as before.
- Graph files carry a format version, `v3` since M9. A workspace that only has another version reports that `index_workspace` must run again. The old file is left in place.

## Values in Kotlin code

Since M11 the worker reports for each function which values reach which calls, properties and results, as [ValueFlow](../../src/main/java/dev/dominikbreu/archlens/extractor/frontend/ValueFlow.java) facts. Local variables are already replaced by what they hold. [Invocation](../../src/main/java/dev/dominikbreu/archlens/extractor/frontend/Invocation.java) facts name the calls involved, including those to libraries, by import or written type if the library is missing. `KotlinFlows` in the server connects functions with each other: it computes what each function returns and what a property stands for until nothing changes, and then maps every call's values to the callee's parameters.

The Java object flow in `extractor/objectflow/` finds receivers from a Spoon model. Kotlin needs no counterpart, because the compiler resolves receivers.

## When functions run

`KotlinExecutions` in the server decides for each function that is passed on [when it runs](LANGUAGE_SEMANTICS.md#nested-callables-and-execution). It first computes how every function runs its function parameters until nothing changes. Of libraries, only inline functions and Compose are known to run what they are given. Then it follows flows back to the code or property they come from. The result is stored as `CallEdge.execution`, and `WorkflowTraversalPolicy` keeps every traversal away from registrations.

## Data flow

1. Discover production files once per module. Keep resource processing and application registration shared.
2. Collect declarations from all frontends before resolving cross-module and cross-language references. Carry module visibility into [symbol resolution](SYMBOL_RESOLUTION.md).
3. Link plain extraction facts into the shared model. Preserve diagnostics for failed units and close frontend resources on every exit.
4. Project the candidate through the existing indexing writer. [Publish](INDEXING_LIFECYCLE.md) the graph and discard extraction state.

## Java migration and persistence

Capture Java-only characterization tests before shared changes. Migrate Java registration and callable identity incrementally behind the shared contract before integrating the production Kotlin frontend. Compare Java results at each step and document intentional correctness changes.

Check persisted graph schema compatibility explicitly. Invalidate incompatible disposable caches and tell the caller to reindex. `ModelCacheSchemaVersionTest` covers this against the former `v1` and `v2` files.

## Distribution and performance

Ship one `archlens.jar` with lazy Kotlin initialization, within the [worker budgets](COMPATIBILITY.md#m10-check-against-the-worker-budgets). Start with full indexing. Design deterministic identities, source fingerprints, module boundaries and dependency tracking for later incremental updates. Keep the graph as the sole persisted architecture representation.

## Standby Kotlin JVM

[ADR 0006](../adr/0006-kotlin-runtime-lifecycle.md) specifies one lazy child process per ArchLens server. Keep the worker JAR inside the distribution with a private classpath. The server owns the process and extracts the nested JAR once for reuse. The worker owns one Kotlin runtime and processes one job at a time.

| Input | Behavior |
| --- | --- |
| Java-only workspace, build scripts only or Kotlin confined to tests | No worker request. An existing worker remains idle until its timeout |
| Kotlin-only workspace | Submit one job covering production Kotlin modules. Skip Spoon |
| Mixed workspace | Submit one job with Kotlin modules and visible Java sources for resolution. Spoon owns Java extraction |
| Reindex or switch workspaces | Reuse the healthy process. Rebuild analysis sessions from current inputs |
| Graph queries and rendering | Read through GraphQuery without waking the worker |

Implemented in M6 by [extractor/kotlin](../../src/main/java/dev/dominikbreu/archlens/extractor/kotlin/package-info.java) and the separate [kotlin-worker](../../kotlin-worker/pom.xml) project. The server copies the nested JAR to a private temporary directory, which the worker removes itself if the server disappears. The channel is the worker's stdin and stdout.

### Lifecycle

1. **Stopped.** Discover production sources and validate paths in ArchLens. Start the worker only when a job needs Kotlin. Overlap startup with independent Java scanning when possible.
2. **Starting.** Require a versioned readiness handshake within a deadline. Use a private channel with bounded frames and request IDs. Reserve stderr for logs and keep MCP stdout separate.
3. **Busy.** Send a complete job description including approved files, module visibility, language settings and classpath. Create fresh project state. Return the facts of a module in as many frames as they need, with repeated texts sent once per frame, and keep the other projects if one fails. A job too large for a frame fails at once. Stage returned declarations, callable signatures, relationships and diagnostics in the parent. Register both languages before linking.
4. **Standby.** Dispose project sessions in a finally block before acknowledging completion. Release job references and discard workspace-specific caches. Retain the JVM, loaded compiler classes and JIT optimizations for ten minutes. Then end the process, because it holds about 660 MiB. The next Kotlin job starts another.
5. **Stopping.** Stop accepting jobs, cancel or finish active work, close sessions, dispose global services once and wait for exit. Bound the wait and terminate an unresponsive child. The worker must also exit on parent loss or channel EOF, including while busy. Clean up the extracted JAR after exit.

On cancellation, discard the candidate and wait for cleanup acknowledgement. On timeout, crash, protocol corruption or failed cleanup, discard unfinished worker output and retire the process. Preserve the active graph according to the [publication policy](INDEXING_LIFECYCLE.md). Report affected modules. Start a fresh worker on the next Kotlin job. Never merge late replies from an earlier request.
