# MCP Tool And Prompt Reference

The server exposes these tools through `tools/list` and `tools/call`.
It also exposes reusable workflow prompts through `prompts/list` and `prompts/get`.

Tool calls run one at a time in the order they arrive. A client may send a query right after
`index_workspace` without waiting: the query sees the new index. `ping` and list requests are
answered while a tool runs.

`index_workspace` returns a `workspaceId`. Every other tool accepts it as an optional argument:

- Omitted: the workspace indexed last in this working directory.
- Given: that workspace, without changing which one is active. Ids survive a server restart in the
  same working directory. An unknown id is an error.

Pass it whenever several agents or tasks share one server, and pass the same id to
`answer_architecture_question` and `compile_architecture_question_to_okf`.

Each run that finds something stores a snapshot. A workspace keeps its latest complete and its latest
partial one, also across restarts. Every tool except `index_workspace` accepts `snapshotId`:

- Omitted: the latest complete snapshot, or the latest partial one if there is no complete one.
- Given: that snapshot, without changing the default. An id that a newer run has replaced is an error,
  which names the retained ones.

When several servers share a cache, each query checks the current workspace marker and snapshot
list before using a graph from memory. The graph and list stay fixed for that call. A publication
during the call becomes visible on the next query.

A client can cancel a call with `notifications/cancelled`. A cancelled call is not answered, and a cancelled
`index_workspace` changes nothing. `index_workspace` sends `notifications/progress` for each stage and module
if the request's `_meta` has a `progressToken`.

## Response Shape

Every `tools/call` response carries the same human-readable text shown in the "Sample output"
blocks below, unchanged, in `content[0].text`. Tools that return list- or record-shaped data
(entrypoints, components, dependencies, graph nodes/edges/paths, use cases, data-flow paths) also
populate `structuredContent` with the same data as JSON, validated against each tool's declared
`outputSchema` (visible via `tools/list`). Diagram-rendering and file-export tools populate
`structuredContent` with a small marker or summary object (e.g. `{diagramType: "mermaid"}` or
`{outputPath, nodeCount, edgeCount}`) since their primary payload is the diagram text or the
written file, not structured data. Clients that only read `content[0].text` continue to work
exactly as before — `structuredContent` is additive.

Graph node and edge items with source-derived evidence include an additive `evidence` object.
It normalizes `derivedFrom`, `sourceFile`, `sourceLine`, numeric `confidence`, categorical
`confidenceBand` (`known`, `inferred`, `ambiguous`, `unknown`), explicit `ambiguous`, and a short
human-readable `evidence` reason. The same fields remain in the item's `properties` map for
filtering and backward compatibility. Confidence is an evidence-strength score, not a statistical
probability.

See `docs/STRUCTURED_OUTPUT.md` for a worked example and why this is worth using from an
agent's instructions, not just from a typed client.

## Workflow Prompts

Prompts are not tool replacements. They are client-selectable workflow templates that
tell an agent which tools to combine for common architecture tasks.

- `analyze_workspace(path)`: index a workspace, list apps, find entrypoints/components,
  and summarize the architecture.
- `generate_architecture_docs(path, focusComponent)`: index a workspace and regenerate
  `docs/ARCHITECTURE.md` plus `docs/SOURCE_ARCHITECTURE_POC.md`.
- `investigate_component(component)`: inspect dependencies, graph neighborhood, and
  change impact for a component.
- `trace_use_case(entrypoint)`: follow an entrypoint through runtime flow, call flow,
  data flow, and timeline views.
- `find_pipeline(filter)`: look for cross-entrypoint or messaging/store-linked pipeline
  chains.
- `architecture_view(app, view, maxNodes)`: render a projection-first architecture view
  from the indexed graph using `render_architecture_view` (and optionally `export_likec4_model`).

---

## `index_workspace`

Analyze one or more Java or Kotlin/JVM project roots and store the resulting architecture model in memory.

The extraction pipeline runs six passes:

1. Components + entrypoints per module (framework detection for Quarkus, Java EE, Spring Boot, generic Java).
2. Injection dependencies across all modules.
3. **Call graph** — actual method invocations between components (`CallEdge` records with
   caller/callee parameter-name mappings). Also enriches each entrypoint with its method's
   parameter names.
4. **Data-flow tracing** — follows each entrypoint parameter through call edges to classified
   sinks (persistence, messaging, http-outbound, event-bus).
5. Container inference.
6. External system inference (REST clients, messaging brokers).

The stored model includes applications, components, entrypoints, interfaces, dependencies,
runtime flows, call edges, and data-flow paths.

Arguments:

- `paths` array of strings, **required**. Project root directories to analyze.
- `classpath` array of strings, optional. Absolute paths of JARs or class directories that the Kotlin
  analysis resolves types against. It applies to this call only. ArchLens never runs a build or
  downloads dependencies. Without a library its types are known only as far as the source names them.
- `force` boolean, optional (default `false`). Index even if nothing has changed.

Example:

```json
{ "paths": ["/path/to/java/project"] }
```

If nothing has changed since the last complete result of the workspace, that result is used again: `reused` is
true and `snapshotId` stays the same. This also works after a restart. ArchLens compares the content of all files
below the given roots (files above 8 MiB by size and time), the supplied libraries, the Java runtime and its own
build. Not compared are directories that indexing never reads: `.git` and other hidden directories,
`node_modules`, and `target`, `build` and `bin` directly in a project directory. A project is always indexed anew
if its last result was partial, a file changed during the run, or indexing looks outside the given roots, for
example for a Maven module next to them. Pass that directory as another path to avoid this.

Besides `workspaceId` and the application, component and entrypoint counts, `structuredContent` has:

- `status`: `complete` if every production source file was processed, `partial` if some file has a problem,
  such as a syntax error. What could be read in such a file is kept. References that stay unresolved do not
  make a run partial. If no file gave a result, the call is an error with status `failed`.
- `reused`, `snapshotId` of the result, and `activeSnapshotId` with `activeStatus` for what queries use by default.
  `activePredatesRequest` is true if an earlier complete snapshot stays the default because this run is
  partial.
- `coverage` per module and language: `discoveredFiles`, `parsedFiles`, `failedFiles` and, for Kotlin,
  `references` counted as `resolved`, `inferred`, `ambiguous` and `unresolved`.
- `startedAt`, `durationMillis`, `stageMillis`, `versions` and `classpathEntries`. Only here `stageMillis` includes
  `storage`, because the stored report is written before storing ends.

A failed or cancelled run leaves all earlier results as they were. `get_index_diagnostics` has the reasons for
a partial one.

Indexing only reads inside the given roots and the Git checkout enclosing each of them (a checkout
at or above your home directory does not count). Symbolic links, Maven modules and Gradle includes
that resolve elsewhere are skipped with a warning on stderr. To include them, pass their directory
as another path. A root that leaves its checkout through a symbolic link is rejected.

Production Kotlin sources are analyzed by a separate JVM that is part of `archlens.jar`. It starts
with the first workspace containing such sources, serves later calls and ends after ten idle minutes
or with the server. Java-only workspaces never start it. If it fails, Java results are kept, the run is
`partial` and the summary contains a line starting with `Warning:`.

From Kotlin sources ArchLens extracts components, main functions, dependencies and calls, including
calls between Kotlin and Java in both directions, and how values move through the code (see
[`trace_data_flow`](#trace_data_flow)).
Types of libraries are only recognized if `classpath` supplies them.

A Kotlin component normally uses its qualified type or source file name as its ID. If a name is
shared, the ID includes the owning app, such as `shop|Main.kt` and `billing|Main.kt`. Their main
entrypoints are `shop|Main.kt#main` and `billing|Main.kt#main`. The `qualifiedName` property stays
`Main.kt` in both apps. Use the IDs returned by `find_components` and `find_entrypoints` in follow-up
calls. Adding or removing a project with a conflicting name can change these IDs.

A call from Java to Kotlin is found wherever it appears: functions of a file, constructors, companions,
objects, `@JvmName`, `@JvmStatic` and `@JvmOverloads`. If it is inside a Java lambda or anonymous
class it is `inferred`. Between Java types, constructor calls, static calls and calls on a local
variable of the same type still yield no edge.

---

## `get_index_diagnostics`

Report how complete the indexed graph is and why something may be missing. Use it before concluding from a
missing component or edge that it does not exist. None of this appears in graph queries.

Arguments (all optional):

- `module` string. Only this module, by exact name. Applies to coverage and diagnostics.
- `language` string. `java` or `kotlin`. Applies to coverage and diagnostics.
- `severity` string. `error`, `warning` or `info`.
- `category` string:
  - `syntax`: the file has a syntax error; what could be read is in the graph
  - `source-failure`: a single file could not be read or analyzed
  - `frontend-failure`: a language's analysis failed for the module, for example because the Kotlin worker ended
  - `identity-collision` reports Kotlin declarations that still share a name or ID within one module
  - `excluded-module`: left out because another module has the same name
  - `deployment-file`: a Docker Compose or Ansible file could not be read
  - `language-version`: analyzed as another Kotlin version than the build declares
- `limit` integer. Maximum diagnostics, default 200, at most 5000.

Source, frontend, syntax and identity errors make a usable result partial. `structuredContent` contains `snapshotId`, `status`, `startedAt`,
`durationMillis`, `stageMillis`, `versions`, `classpathEntries`, `snapshots` (the retained ones, the default
first), `coverage`, `diagnostics`, `diagnosticCount` and `limitations`. The limitations say what the analysis
does not do for the languages found.

Example, everything that went wrong in Kotlin files:

```json
{ "language": "kotlin", "severity": "error" }
```

---

## `list_apps`

List recognized applications, modules, and packaging types from the indexed model.
The summary includes total components, entrypoints, interfaces, dependencies, runtime flows,
call edges, and data-flow paths.

A module whose production sources are all Kotlin is listed with technology `kotlin`, unless its
build names a framework.

Arguments: none.

---

## `find_entrypoints`

Return architecturally relevant entry points. All filters are combinable.

Arguments:

- `appId` string, optional. Partial app ID filter.
- `type` string, optional. One of `REST_ENDPOINT`, `JMS_CONSUMER`, `MESSAGING_CONSUMER`,
  `MESSAGING_PRODUCER`, `CDI_EVENT_OBSERVER`, `SCHEDULER`, `EJB_BUSINESS_METHOD`,
  `RMI_ENDPOINT`, `MAIN_METHOD`, `STREAM_COLLECTOR`, `UI_ROOT`, `UI_EVENT`, `EVENT_BUS_CONSUMER`, `WEBSOCKET_ENDPOINT`,
  `SSE_ENDPOINT`, `GRPC_METHOD`, `UNKNOWN`.
- `httpMethod` string, optional. Filter REST endpoints by HTTP verb: `GET`, `POST`, `PUT`,
  `DELETE`, `PATCH`, `HEAD`, or `OPTIONS`. Case-insensitive.
- `path` string, optional. Filter by path prefix — returns all REST endpoints at or below
  this path. Works with and without path variables: `/customer` returns `/customer`,
  `/customer/{id}`, `/customer/{id}/address/{aid}`, …; `/customer/{id}` returns
  `/customer/{id}`, `/customer/{id}/address/{aid}`, … but not the bare `/customer`
  collection endpoint.
- `language` string, optional. `java` or `kotlin`, the language of the declaring component.

`primary` is present and `true` on a `MAIN_METHOD` that the build names as the one it starts (Maven
packaging plugins or `start-class`, Gradle `application`, Compose Desktop or Spring Boot). Other main
methods are listed without it.

Messaging entrypoints carry `channelName` (Reactive Messaging channel), `broker`
(`KAFKA`, `MQTT`, `AMQP`, `RABBITMQ`, `PULSAR`, `IN_MEMORY`, or `UNKNOWN`), and `topic`
(broker-side destination — Kafka topic, AMQP address, RabbitMQ queue/exchange — when set
in configuration; falls back to the channel name otherwise).

The broker is resolved from `mp.messaging.{incoming|outgoing}.{channel}.connector` in
`application.properties` / `application.yaml`. Channels with no `connector` property that
are referenced by both an `@Incoming` and an `@Outgoing` declaration in the same module
are tagged `IN_MEMORY` (SmallRye in-memory channel — internal handoff, no external broker,
no external system created). The same fields are populated on `InterfaceEntry` records.

Compose content passed to `application`, `setContent` and similar functions is a `UI_ROOT`. Functions that
Compose runs when the user does something are `UI_EVENT`, with the event as `path`, for example
`Button.onClick` or `clickable`. A handler passed through composables of the workspace is found at its origin.
Handlers that only change what is shown or call another handler are left out. Without Compose on the
classpath, functions are recognized by import, argument name and whether they are written behind the call. This needs
single imports: names from `import androidx.compose.material3.*` are only known with the library on the classpath.

Spring Boot projects are detected from Maven/Gradle build metadata and Spring annotations.
Without `@Repository`, Java types in Spring modules are repositories by what they inherit, whatever their name:

- Interfaces and `@Component` classes that inherit from a repository, for example `JpaRepository` or an interface with
  `@Repository`. The bases in between may be in any indexed module. `derivedFrom` is `type-relation`.
- Interfaces with an unknown library base, if several signs agree: the base is called `...Repository` and is given a
  type of the project or the interface declares queries (`findAllByCity`, `@Query`), or it declares queries and its
  base is given an entity. Interfaces that a class of the project implements are left out. `derivedFrom` is
  `repository-signs` with confidence 0.7.

Those with `@NoRepositoryBean` are only bases.
The extractor reports Spring REST controllers as `REST_ENDPOINT` entrypoints, scheduled
methods as `SCHEDULER`, Kafka and Rabbit listeners as `MESSAGING_CONSUMER`, and JMS
listeners as `JMS_CONSUMER`. Feign, RestTemplate, WebClient, KafkaTemplate,
RabbitTemplate, and JmsTemplate calls are reported as interfaces when literal or
application config-backed destinations are visible in source.

Each entrypoint also includes a `parameters` list (method parameter names populated during
call-graph extraction), which powers `trace_data_flow`.

Example — all GET endpoints:

```json
{ "httpMethod": "GET" }
```

Example — all endpoints under `/customer`:

```json
{ "path": "/customer" }
```

Example — all GET endpoints under `/customer` (resource collection + individual reads):

```json
{ "httpMethod": "GET", "path": "/customer" }
```

Example — all sub-resources of a specific customer (not the collection endpoint):

```json
{ "path": "/customer/{id}" }
```

Example — all REST endpoints:

```json
{ "type": "REST_ENDPOINT" }
```

Example — all PUT REST endpoints:

```json
{ "type": "REST_ENDPOINT", "httpMethod": "PUT" }
```

Example — find messaging consumers in a specific module:

```json
{ "appId": "order-service", "type": "MESSAGING_CONSUMER" }
```

---

## `find_components`

Return architecture-relevant components.

Arguments:

- `appId` string, optional. Partial app ID filter.
- `type` string, optional. One of `REST_RESOURCE`, `SERVICE`, `REPOSITORY`, `ENTITY`,
  `EJB_STATELESS`, `EJB_STATEFUL`, `EJB_SINGLETON`, `MESSAGE_DRIVEN_BEAN`, `SCHEDULER`,
  `HTTP_CLIENT`, `CDI_EVENT_CONSUMER`, `CDI_EVENT_PRODUCER`, `REMOTE_SERVICE`, `UTILITY`,
  `UNKNOWN`.
- `technology` string, optional. For example `spring`, `quarkus`, `javaee`, or `jpa`.
- `language` string, optional. `java` or `kotlin`. It selects components only; follow-up calls such as
  `call_flow` or `query_architecture_graph` with `paths` still cross languages.

---

## `get_component_dependencies`

Return relevant dependencies for a component.

Arguments:

- `componentId` string, optional. Component ID returned by `find_components`, such as
  `com.example.UserService` or `shop|Main.kt`.
- `name` string, optional. Partial component simple-name match.
- `depth` integer, optional. Traversal depth, default `1`, maximum `5`.
- `condensed` boolean, optional. Remove utility or unknown intermediaries, default `true`.
- `includeExternal` boolean, optional. Also list the types of supplied libraries that the components
  use, default `true`. Such entries are `USES_EXTERNAL_TYPE` edges to an `ExternalType` node, not to
  a component. Only Kotlin sources indexed with a `classpath` have them.

Each entry has `origins`, the ways in which the component uses the target: `property-type`,
`constructor-parameter`, `parameter-type`, `return-type`, `supertype`, `type-use`, `construction`,
`call`, `read`, `write` and `callable-reference`. Java reports the property, parameter and return
types only. No origin but `call` and `construction` says that code of the target runs.

Example:

```json
{ "name": "OrderService", "depth": 2 }
```

---

## `infer_containers`

Group components into logical containers (API, service, repository, domain, messaging,
scheduling).

Arguments:

- `appId` string, optional. Partial app ID filter.

---

## `render_mermaid_flowchart`

Render a Mermaid flowchart for static architecture views.

Arguments:

- `appId` string, optional. Partial app ID filter.
- `level` string, optional. One of `system`, `container`, `module`, or `component`.
  Default is `component`.

At `level=system`, external systems inferred from REST clients and Reactive Messaging
channels are rendered alongside the application(s) with directed labelled edges.

Example — system-level diagram:

```json
{ "level": "system" }
```

Setting `ARCHLENS_MCP_EXPERIMENTAL_C4=true` when starting the server switches the `system`
and `container` levels to Mermaid's experimental `C4Context`/`C4Container` diagram types.
`module` and `component` levels are unaffected. C4 output renders on GitHub and Mermaid
Live but not in every IDE preview — hence opt-in.

---

## `call_flow`

Return the runtime call flow for an entry point: ordered steps and a Mermaid `sequenceDiagram`.

When an effective transaction policy is known, each structured step additionally exposes
`method`, `transactionPolicy`, `transactionTransition`, `transactionScopeId`,
`transactionConfidence`, and `transactionLimitations`. Scope inference does not traverse the
messaging/event-bus boundaries already excluded by workflow traversal. Spring steps retain an
explicit proxy/runtime-semantics limitation.

Effective policies are resolved from Spring, Jakarta/Javax, Quarkus, and EJB annotations,
inherited type declarations, EJB defaults, Spring XML `tx:advice`/`aop:advisor` rules, and EJB
`ejb-jar.xml` container-transaction declarations. Method declarations override type declarations;
exact descriptor rules override defaults. Programmatic APIs stop confirmed scope inference.
Unresolvable Spring pointcuts remain standalone `TransactionBoundary` evidence with
`declarationLevel=xml-unresolved`, reduced confidence, and an explicit limitation. Self-invocation
and coexisting XML/annotation advice likewise remain visible instead of being treated as certain
runtime proxy behavior.

When call-graph data is available (after a full `index_workspace`), the tool performs a
DFS over actual method-call edges from the entrypoint method — each step’s `via` field
shows the real called-method name or HTTP method+path. Without call-graph data it falls
back to BFS over injection-dependency edges.

Each participant is declared as `Name«stereotype»`, where `stereotype` is the component's
lowercased architectural role (e.g. `rest_resource`, `service`, `repository`). Participants
are ordered by first appearance in the flow, and grouped into per-application `box`
sections when the flow spans more than one application. Synchronous calls use `->>`;
calls into a messaging or event-bus target use the async `-->>` arrow. Diagrams are
`autonumber`ed and each participant is activated (`+`) on first call and deactivated at
the end of the diagram, so the sequence's nesting mirrors the actual call depth.

Edge labels carry the actual called method name from the call graph. The first edge from
Client shows the HTTP method+path or channel name.

Arguments:

- `entrypointId` string, optional. Entrypoint ID from `find_entrypoints`.
- `entrypointName` string, optional. Entrypoint path, name, or `'METHOD /path'`
  (e.g. `'GET /account'`) for HTTP-method disambiguation.

Example:

```json
{ "entrypointName": "createOrder" }
```

Example — disambiguate by HTTP verb:

```json
{ "entrypointName": "POST /account" }
```

Sample output:

```
%%{init: {"theme": "base", "themeVariables": {"primaryColor": "#f5f5f5", "primaryBorderColor": "#9e9e9e", "primaryTextColor": "#212121", "lineColor": "#607d8b", "clusterBkg": "#fafafa", "clusterBorder": "#b0bec5"}}}%%
sequenceDiagram
    autonumber
    actor Client
    participant OrderResource as OrderResource«rest_resource»
    participant OrderService as OrderService«service»
    participant OrderRepository as OrderRepository«repository»
    Client->>+OrderResource: POST /orders
    OrderResource->>+OrderService: create
    OrderService->>+OrderRepository: save
    deactivate OrderRepository
    deactivate OrderService
    deactivate OrderResource
```

---

## `render_use_case_timeline`

Render a Mermaid `flowchart` of the sequential execution steps of one or more use cases. Each
use case becomes a subgraph containing one left-to-right chain; each component hop is a node
shaped and coloured by its architectural role. Execution depth reads as chain length.

Useful for comparing how deeply different entry points penetrate the stack and which
components are involved at each step.

> This was a `gantt` chart until 2026-08-16. Gantt is a duration primitive and these steps are
> ordinal, so each bar was one slot wide — `1/N` of the chart for a flow of N steps — which is
> far too narrow to hold a component label. Mermaid pushed the labels outside the bars and the
> trailing ones clipped off the canvas. Flowchart nodes size themselves to their text instead.

Arguments:

- `entrypointId` string, optional. Filter to a single use case by entrypoint ID.
- `entrypointName` string, optional. Filter by entrypoint name or HTTP path (partial match).
  Prefix with an HTTP verb to disambiguate same-path endpoints: `"GET /account"` selects the
  GET handler, `"POST /account"` selects the POST handler.
- `maxUseCases` integer, optional. Maximum sections to render, deepest first. Default `5` when
  no filter is given, `25` when `entrypointId` or `entrypointName` narrows the set.
- `maxDepth` integer, optional. Maximum call-chain steps per section. Default `5`.

When more use cases match than fit, the deepest are kept and the result reports
`useCasesMatched`, `useCasesShown`, and a `truncationHint`. Filter to one entry point for a
chart that is readable rather than a sample of the workspace.

Example — all use cases:

```json
{}
```

Example — single use case:

```json
{ "entrypointName": "createOrder" }
```

Sample output:

```
flowchart LR
    subgraph uc0["GET /orders/{id}"]
        direction LR
        uc0s0(["OrderResource.GET /orders/{id}"])
        uc0s1("OrderService.find")
        uc0s0 --> uc0s1
        uc0s2[("OrderRepository.findById")]
        uc0s1 --> uc0s2
    end
    subgraph uc1["forward"]
        direction LR
        uc1s0(["OrderForwarder.scheduler"])
        uc1s1("OrderBuffer.peek")
        uc1s0 --> uc1s1
    end
    classDef entrypoint fill:#bbdefb,stroke:#1e6bb8,color:#0d2a47
    classDef service fill:#b2dfdb,stroke:#00796b,color:#00352f
    classDef repository fill:#c8e6c9,stroke:#2e7d32,color:#12300f
    classDef scheduler fill:#ffecb3,stroke:#ff8f00,color:#4d2c00
    class uc0s0 entrypoint
    class uc0s1 service
    class uc0s2 repository
    class uc1s0 scheduler
    class uc1s1 service
```

---

## `detect_use_cases`

Detect business use cases from indexed entrypoints and their call chains.

One use case is produced per entrypoint. Names are auto-derived from entrypoint metadata
(HTTP method + camelCase-to-title conversion, channel name, scheduler name, etc.) and can
be overridden via a JSON config file.

When call-graph data is available, each use case includes a method call chain
(`ComponentA.methodX → ComponentB.methodY`). Without call-graph data the tool falls back
to injection-dependency traversal and emits a warning.

Arguments:

- `configFile` string, optional. Path to a JSON naming-config file with the format:
  ```json
  {
    "names": {
      "com.example.OrderResource#createOrder": "Create Order",
      "com.example.DeviceConsumer#handle:msg-in:device-events": "Process Device Event"
    }
  }
  ```
- `module` string, optional. Filter results by app/module ID (partial match).
- `maxDepth` integer, optional. Maximum call-chain steps shown per use case. Default `5`.

Example — auto-detect all use cases:

```json
{}
```

Example — detect with a naming config and module filter:

```json
{
  "configFile": "/path/to/use-cases.json",
  "module": "order-service",
  "maxDepth": 3
}
```

Sample output:

```
Detected 4 use case(s):

## POST Create Order
  id:           com.example.api.OrderResource#createOrder
  type:         REST_ENDPOINT
  channel/path: /orders
  components:   OrderResource, OrderService, OrderRepository
  call chain:
    - OrderResource.createOrder → OrderService.create
    - OrderService.create → OrderRepository.save

## Process order-events
  id:           com.example.messaging.OrderConsumer#handle:msg-in:order-events
  type:         MESSAGING_CONSUMER
  channel/path: order-events
  components:   OrderConsumer, OrderService
```

---

## `trace_data_flow`

Trace how entrypoint parameters flow through the call graph to architectural sinks.

A sink is any call that reaches a `REPOSITORY` component (persistence), an `HTTP_CLIENT`
component (http-outbound), or a call edge with kind `messaging` or `event-bus`. Parameter
names are tracked across call hops using the `paramMapping` captured at each call site;
when the mapping is absent the name is carried forward as a best-effort approximation.
When the argument expression is non-trivial — a constructor call, nested invocation, or
ternary that wraps a tracked variable — the mapping is still recorded, and the callee
parameter is listed in `syntheticParamMappings` on the call edge so consumers know the
hop relied on a heuristic descent rather than a direct variable reference.
Analysis runs without the project's classpath, so one unknown library type can leave a
call to the project's own method unbound (typically inside a lambda). For calls on `this`
or on a field, the callee is then matched by receiver type, name, and arity; the mapping
is left empty when more than one method fits.

**Two-phase pipeline support (store sinks):** writes to shared in-memory state fields
(e.g. `ConcurrentHashMap` caches) inside a `MESSAGING_CONSUMER` entrypoint are reported
as `store` sinks, even though no direct call edge connects the consumer to a downstream
component. For `SCHEDULER` and `MESSAGING_PRODUCER` entrypoints, the tracer
automatically seeds tracking from any shared-state field that the entrypoint or its
transitively called methods read — even when the entrypoint declares parameters of its
own — so producer paths cover both their argument flow and the cached state they publish.
The resulting path's `trackedParam` is the field name, allowing agents to stitch a
consumer's `store` sink to the matching producer/scheduler path. When a write's
right-hand side is itself a field read on the same bean (`outbox = inbox`), the tracer
records `sourceFieldName` so the data-flow keeps a `store` sink on paths tracking the
upstream field.

**Shared-state denylist:** field types `Logger`, `Log`, `Slf4j`, `Tracer`, and any type
prefixed with `Audit` are excluded from shared-state heuristics to prevent logging or
audit infrastructure from being reported as store sinks.

**Return-value flow:** when a call site binds the invocation result to a local
(`Order o = orderService.lookup(id)`) and the callee returns one of its parameters,
the call edge records `assignedToVar` and `returnsTracked=true`. The tracer adds
`assignedToVar` to the entrypoint's tracked names so persistence/messaging hops
downstream of the assignment are still visible.

**Reassigned-local pruning:** when a caller-method local is rebound to a fresh
invocation result (`order = service.lookup(id)`) before reaching a call site, the
edge's `killedTrackedNames` lists that local. The tracer drops the original tracking
at that edge so we no longer report sinks reached by the stale binding.

**Receiver evidence and ambiguity:** call edges carry `receiverEvidence`,
`receiverConfidence`, and, when visible, `receiverLocalName`. These fields describe how
the extractor decided that a method call target belongs to a component. Direct business
getter calls are still kept as real flow evidence: `dto.getId()` and
`dto.getInvoiceNumber()` produce calls on the DTO receiver and retain the receiver local
name (`dto`). What is deliberately not treated as strong evidence is an unresolved
chained call such as `dto.getId().equals(...)` when the accessor return type cannot be
resolved and the only project match comes from scanning for another component with a
method named `getId`. Those edges are retained as possible evidence with
`receiverEvidence=accessor-name-fallback`, `receiverConfidence=0.20`, and
`ambiguous=true`, so graph clients can inspect them without default workflows following
them. Accessor chains that represent collection-state ownership, such as
`store().cache().put(...)`, are represented separately as
`receiverEvidence=accessor-state-owner` with medium confidence.

**Inherited Java code:** a component runs the methods it inherits from base classes and default methods of its own
module itself, so their calls, sinks and state accesses are attributed to the component. `fromCallable` names the
base class that declares the code, and `super.x()` is a call within the component. For each subclass:

- Calls on the object itself reach the subclass's overrides.
- A field of a base class whose declared type names no component, such as `CrudRepository<T, ID>`, holds what the
  subclass passes to `super(...)`, or else the component its type arguments select. These calls have
  `receiverEvidence=inherited-field`. If several components are possible, there is no edge.
- Only inherited methods that indexed Java code calls in the component are followed.
- In inherited code, calls on a parameter or local variable with several possible targets are left out. They depend on
  the caller, not on the subclass.

Base classes in other modules are not followed. Messaging destinations and `EntityManager` operations in base classes
that are no components are not reported either.

**Kotlin:** values are followed exactly instead of by name. A sink is reported only if the code hands the
tracked value to it, through local variables, scope functions, extension receivers, lambdas run in place,
captured variables, properties, `lazy` and class delegates, or results of other functions. The following is
assumed:

- The result of a library call, and of a function whose code is unknown, depends on everything it is given.
- An object consists of its constructor's arguments. Reading one of its properties therefore yields all of them.
- A condition is not part of the value it decides about.
- A call on an interface or an abstract method runs every implementation that is a component by the rules for Java:
  a type with an annotation of the framework or, in a module without a known framework, any type. Up to 25 are
  followed, more are marked `receiverExpansionCapped`.
- Properties that code changes after construction, and collections or observable values they hold, are shared
  state. Properties of data and value classes are not. Writes are `store` sinks, reads seed tracking as above.

Entrypoints without parameters are tracked as `*`, which stands for the whole run: it reaches everything
that is called. At most 5,000 Kotlin functions are entered per
entrypoint. If there are more, the paths of the entrypoint have `truncated: true`, sinks may be missing, and
`get_index_diagnostics` has a `data-flow-limit` warning.

**Sink kinds:** `persistence`, `messaging`, `http-outbound`, `event-bus`, `store`,
`file-outbound`, `object-storage`, `unknown`. Components carrying the stereotype
`object-storage` or `file-outbound` are classified accordingly even when their
component type is `HTTP_CLIENT`. Direct invocations against
`java.nio.file.Files` (→ `file-outbound`), `software.amazon.awssdk.services.s3.*`,
or `com.azure.storage.*` (→ `object-storage`) are detected even when the callee is
not a project component, via {@code outbound_sink_sites} captured during call-graph
extraction. Sinks land on the entrypoint method's data-flow path at depth 0.

Structured sink results include destination metadata (`entityType`, `persistenceUnitName`,
`repositoryOperation`, `channel`, `broker`, `topic`) when known and the normalized `evidence`
object when source evidence is available. Human-readable sink lines show the confidence band
alongside the source location.

**New entrypoint families:** `EVENT_BUS_CONSUMER` (Vert.x `eventBus.consumer(addr, handler)`),
`WEBSOCKET_ENDPOINT` (`@ServerEndpoint` + `@OnMessage`), `SSE_ENDPOINT` (REST methods
producing `text/event-stream` or with an `SseEventSink`/`Sse` parameter or return type),
and `GRPC_METHOD` (classes annotated `@GrpcService`, implementing `BindableService`, or
extending a generated `*Grpc.*ImplBase` stub — every public non-`bindService` method
becomes a `GRPC_METHOD` entrypoint).

**Kotlin coroutines and streams:** values are followed into code that a call starts (`launch`, `async`),
waits for (`withContext`) or collects from a cold flow built in the workspace, including what it emits.
They are not followed into code that is only registered. The collector of a stream kept in a property, such as
a `StateFlow`, or of a flow of unknown origin is a `STREAM_COLLECTOR` entrypoint with the stream's name as
`path`. Setting the state ends the path in a `store` sink, which `WORKFLOW_LINK` connects with the collector.
A `UI_ROOT` that reads the state is linked as well, but a `UI_EVENT` is not, because the user causes it. Both
are tracked as `*` if they take no parameters, without a path for each state they read.

**Cross-entrypoint linkage (`linkedPathIds` / `WORKFLOW_LINK`):** every `store` sink carries a
`linkedPathIds` list pointing to the IDs of downstream `DataFlowPath`s whose entrypoint
transitively reads the same `(fieldOwnerComponentId, fieldName)`. This makes the
consumer → cache → producer/scheduler hand-off explicit so agents do not need to match
field names heuristically. The raw relation is projected as a `LINKS_TO` sink edge in
the property graph; the canonical path-to-path continuation is projected as
`WORKFLOW_LINK` (see `query_architecture_graph`).
Shared-state reads are also recorded when a scheduler or service calls a getter-like
method on another component and that method returns the shared field directly or calls
through it, for example `return cache` or `return cache.keySet()`.

Requires call-graph data from `index_workspace`. Without it, the paths list will be empty.

Arguments:

- `entrypointId` string, optional. Filter by entrypoint ID (partial match).
- `entrypointName` string, optional. Filter by entrypoint name or HTTP path (partial match).
  Prefix with an HTTP verb to disambiguate same-path endpoints: `"GET /account"` selects the
  GET handler, `"POST /account"` selects the POST handler.
- `param` string, optional. Filter by tracked parameter name.
- `sinkKind` string, optional. Filter by sink kind: `persistence`, `messaging`,
  `http-outbound`, `event-bus`, `store`, `file-outbound`, `object-storage`, or `unknown`.

Example — trace all data-flow paths:

```json
{}
```

Example — trace paths for a specific endpoint:

```json
{ "entrypointName": "createOrder" }
```

Example — find all paths that reach a persistence sink:

```json
{ "sinkKind": "persistence" }
```

Example — trace a specific parameter:

```json
{ "entrypointName": "POST /orders", "param": "order" }
```

Example — find all store sinks (shared in-memory state writes from messaging consumers):

```json
{ "sinkKind": "store" }
```

Sample output — REST entrypoints:

```
3 data-flow path(s):

## POST /orders → param: order
  id: com.example.api.OrderResource#createOrder#order
  flow:
    1. OrderResource.createOrder (as 'order')
    2. OrderService.create (as 'dto')
    3. OrderService.create (as 'dto')
  sinks:
    - [persistence] OrderRepository.save  (OrderService.java:24)
    - [messaging] emitter.send  (OrderService.java:27)

## GET /orders/{id} → param: id
  id: com.example.api.OrderResource#getOrder#id
  flow:
    1. OrderResource.getOrder (as 'id')
    2. OrderService.find (as 'id')
  sinks:
    - [persistence] OrderRepository.findById  (OrderService.java:17)
```

Sample output — two-phase pipeline (`MESSAGING_CONSUMER` → cache → `SCHEDULER`):

```
2 data-flow path(s):

## handle (device-snapshots) → param: snapshot
  id: com.example.DeviceConsumer#handle:msg-in:device-snapshots#snapshot
  flow:
    1. DeviceConsumer.handle (as 'snapshot')
    2. StateCache.put (as 'snapshot')
  sinks:
    - [store] stateCache  field owner: StateCache  (DeviceConsumer.java:42)

## processSnapshots → param: stateCache
  id: com.example.scheduler.SnapshotProcessor#processSnapshots#stateCache
  flow:
    1. SnapshotProcessor.processSnapshots (as 'stateCache')
    2. StateCalculator.calculate (as 'entry')
  sinks:
    - [messaging] mqttEmitter.send  (StateCalculator.java:67)
    - [persistence] SnapshotRepository.save  (StateCalculator.java:72)
```

The matching field name (`stateCache`) in both paths identifies the shared state linking the
two phases. The consumer's `store` sink also carries
`linkedPathIds: ["com.example.scheduler.SnapshotProcessor#processSnapshots#stateCache"]`,
so agents can stitch the cross-phase pipeline without name matching.

---

## `render_pipeline`

Render an end-to-end Mermaid `flowchart TD` for a multi-phase pipeline by stitching
multiple `DataFlowPath`s across entrypoint boundaries. Where `call_flow`
shows the call chain rooted at a single entrypoint, and `trace_data_flow` produces
textual per-path output, `render_pipeline` follows `DataFlowSink.linkedPathIds`
through the shared workflow linker to produce one connected diagram per chain.

A *pipeline chain* is an ordered sequence of segments where each segment's
entrypoint is reached from the previous segment via either:

- a `STORE` sink (in-memory shared field) — boundary rendered as a cylinder
  labelled `OwnerComponent.fieldName`, styled as a data store
- a `MESSAGING` sink with a resolved channel — boundary rendered as a stadium
  labelled with the channel name, styled as a message broker
- an `EVENT_BUS` sink — boundary rendered as a circle

Per-segment call steps are shaped by the component's architectural role
(rounded rectangle for SERVICE, cylinder for REPOSITORY, parallelogram for HTTP_CLIENT,
stadium for SCHEDULER / MESSAGING_CONSUMER, etc.).

Arguments:

- `entrypointName` string, optional. Filter chains whose root entrypoint name or HTTP path
  contains this substring. Prefix with an HTTP verb to disambiguate same-path endpoints:
  `"GET /account"` selects the GET handler, `"POST /account"` selects the POST handler.
- `channel` string, optional. Filter chains that pass through a messaging link
  whose channel name contains this substring.
- `maxDepth` integer, optional, at least 1 (default: all). Maximum number of pipeline
  segments shown per chain; indexing records up to 32. A cut chain is preceded by a
  `%% truncated: N of M segments` comment.
- `maxChains` integer, optional (default 5). Maximum number of distinct chains
  rendered in one response.

Up to 100 chains are recorded per root entrypoint. Entrypoints that all hand off to each other, such as listeners
using the same tables, can follow each other in far more orders. Then fewer chains are recorded, which together show
every handoff that can be reached from the root on the shortest way. They are preceded by a `%% limited:` comment.

Requires `index_workspace` to have been called first. Chain quality depends on
typed workflow links derived from `DataFlowSink.linkedPathIds` — i.e. channel
names and field names must be resolvable from source. When a sink carries no
`linkedPathIds` the diagram ends at that sink node and no forwarding arc is drawn;
this is correct behaviour, not a rendering error. When no chains are found at all
the tool returns a structured diagnostic with counts for data-flow paths, linked
sinks, messaging sinks, unresolved destinations, consumer topics, persistence
writes, and persistence reads.

Spring pipeline stitching supports these handoff kinds:

- `MESSAGING`: source-derived Spring messaging producers such as `KafkaTemplate.send(...)`
  are linked to `@KafkaListener` / `@RabbitListener` / `@JmsListener` entrypoints when
  broker and destination match after Spring config placeholder resolution.
- `STATE_HANDOFF`: shared-field writes are linked to downstream entrypoints that read the
  same `(fieldOwnerComponentId, fieldName)` pair.
- `PERSISTENCE_HANDOFF`: repository write sinks such as `save*` / `delete*` are linked to
  downstream repository read paths such as `find*` / `get*` / `exists*` when entity metadata
  matches. These links carry lower confidence than direct messaging links.

When no chains render, use the diagnostic counts to decide whether config resolution,
producer extraction, or repository handoff metadata is missing.

Example output sketch (single chain, two segments). Like all `render_*` diagram tools,
the output is preceded by a shared `%%{init: ...}%%` theme directive as its first line:

```mermaid
%%{init: {"theme": "base", "themeVariables": {"primaryColor": "#f5f5f5", "primaryBorderColor": "#9e9e9e", "primaryTextColor": "#212121", "lineColor": "#607d8b", "clusterBkg": "#fafafa", "clusterBorder": "#b0bec5"}}}%%
flowchart TD
    S0_0(["RecordIngestor.consume"])
    S0_1["RecordIngestor.consume"]
    S0_2["RecordStore.put"]
    B1[("RecordStore.records")]
    S1_0(["RecordDispatcher.dispatchAll"])
    S1_1["RecordDispatcher.dispatchAll"]
    S1_2(["recordsInternal"])

    S0_0 -->|consume| S0_1
    S0_1 -->|put| S0_2
    S0_2 -->|put| B1
    B1 -->|dispatchAll| S1_0
    S1_0 -->|dispatchAll| S1_1
    S1_1 -->|send| S1_2
```

---

## `render_source_overview`

Render a package-aware Mermaid source overview with component nodes and dependency edges.

Arguments:

- `maxComponentsPerPackage` integer, optional. Default `25`.

---

## `render_component_dependency_diagram`

Render a focused Mermaid dependency diagram for one component.

Arguments:

- `componentId` string, optional. Component ID.
- `name` string, optional. Component simple name or partial qualified-name match.
- `depth` integer, optional. Default `2`.
- `includeExternalTypes` boolean, optional. Show the types of supplied libraries that the components
  use. Default `false`.

Example:

```json
{ "name": "OrderService", "depth": 3 }
```

---

## `render_dependency_map`

Render an aggregated Mermaid dependency map grouped by source responsibility.

Arguments: none.

---

## `query_architecture_graph`

Query the indexed architecture model as a graph. The graph view includes applications,
components, entrypoints, interfaces, containers, deployments, runtime flows, data-flow
paths, data-flow sinks, persistence units, datasources, safe database endpoints,
branch-aware data-flow topology nodes, and their relationships.

Arguments:

- `action` string, optional. One of `summary`, `find_nodes`, `find_edges`, `neighborhood`,
  `paths`, or `impacted_by`. Default `summary`.
- `label` string, optional. Node label for `find_nodes`, for example `Component`,
  `Entrypoint`, or `Deployment`; edge label for `find_edges`, for example `DEPENDS_ON`.
- `query` string, optional. Free-text node search.
- `filters` object, optional. Property filters. Values may be exact or partial text matches,
  or numeric comparisons such as `{"confidence":"<=0.6"}`.
- `nodeId` string, optional. Required for `neighborhood` and `impacted_by`.
- `fromId` string, optional. Required for `paths`.
- `toId` string, optional. Required for `paths`.
- `direction` string, optional. One of `in`, `out`, or `both` for `neighborhood`.
- `maxDepth` integer, optional. Traversal depth for `paths` or `impacted_by`.
- `includeInferred` boolean, optional, default `false`. `paths` and `impacted_by` follow confirmed
  relationships only. With `true` they also follow edges whose `resolution` is not `resolved`
  and `REGISTERS` edges.
- `limit` integer, optional, at most 50000. Maximum returned rows. For `find_nodes`, omitting
  `limit` returns all matching nodes; every other action defaults to 256. When a limit cuts the
  result, the text ends with a `Truncated:` line and `structuredContent` has `truncated: true`.
- Common shorthand filters are also accepted as top-level args:
  `type`, `technology`, `language` (components), `module`, `packageName`, `entrypointReachable`,
  `workflowRelevant`, `businessRelevant`, `infrastructureRole`, `primaryRole`,
  `supportRole`, `agentCategory`, `classificationEvidence`, `isCrossModule`,
  `isRuntimeRelevant`, and `isCondensable`.

Structured result shapes depend on the action. Each collection shape also carries
`truncated: true` when `limit` cut it:

| Action | `structuredContent` |
| --- | --- |
| `summary` | object with `action`, counts, and label maps |
| `find_nodes`, `impacted_by` | `{ "action": "...", "nodes": [...] }` |
| `find_edges`, `neighborhood` | `{ "action": "...", "edges": [...] }` |
| `paths` | `{ "action": "paths", "paths": [...] }` |

Useful graph properties include:

- Evidence-bearing nodes and edges use the shared properties `derivedFrom`, `sourceFile`,
  `sourceLine`, `confidence`, `confidenceBand`, `ambiguous`, and `evidence`. `known` means direct,
  high-strength evidence; `inferred` means a supported derivation; `ambiguous` is review material
  excluded from default workflow truth; `unknown` means no useful strength could be established.
  Use `filters` such as `{"confidenceBand":"ambiguous"}` to review uncertain graph facts.

- Component nodes: `componentType`, `qualifiedName`, `packageName`, `module`, `technology`,
  `sourceFile`, `sourceLine`, `confidence`, `fanIn`, `fanOut`, `entrypointReachable`,
  `architecturalWeight`, `workflowRelevant`, `businessRelevant`, `infrastructureRole`,
  `noiseScore`, `workflowBridgeScore`, `primaryRole`, `supportRole`, `agentCategory`,
  and `classificationEvidence`. Use `agentCategory=core-workflow` for first-pass
  business flow discovery and `supportRole` when looking for supporting infrastructure
  such as configuration, mappers, Redis locks, migration initializers, converters, or
  tenant/security support. `architecturalWeight` is noise-aware: utility,
  formatter/parser/mapper/logger/config, DTO-ish, and unknown components are downranked
  even when their fan-in is high; workflow bridges, entrypoints, schedulers,
  repositories, outbound clients, and state handoffs are promoted. Self-only state
  access is treated as local implementation detail; cross-component `STATE_HANDOFF`
  evidence carries the workflow bridge signal.
- Entrypoint nodes: `entrypointType`, `protocol`, `httpMethod`, `path`,
  `channelName`, `broker`, `topic`, `triggerKind` (`CRON`/`FIXED_RATE`/`FIXED_DELAY`/`EVERY`,
  `SCHEDULER` entrypoints only), `triggerExpression` (the raw declared value), `parameters`,
  `componentId`, and `primary` (`true` on the main method the build starts, otherwise absent).
- Interface nodes: `interfaceType`, `path`, `module`, `technology`. Messaging interfaces
  additionally expose `broker` (incl. `IN_MEMORY`) and `topic`, so separate inbound
  and outbound channels remain queryable even when no pipeline link connects them.
  REST interface nodes (`interfaceType=rest_endpoint`) are queryable through
  `query_architecture_graph`, but public graph exports omit them from
  `snapshot.nodes` because executable `Entrypoint` nodes already represent the
  same HTTP surface.
- Container nodes (label `Container`): inferred application layer buckets such as
  `api`, `service`, `repository`, `domain`, or `scheduling`. Properties:
  `appId`, `technology`, `derivedFrom`. These nodes are queryable through
  `query_architecture_graph`, but public graph exports omit them from
  `snapshot.nodes` because they are synthetic grouping hints.
- ExternalSystem nodes: `externalSystemKind`, `technology`.
- ExternalType nodes (label `ExternalType`): types a supplied library declares, found by the Kotlin
  analysis. Properties: `qualifiedName`, `packageName`. A name that no library proves never becomes
  one.
- ConfigProperty nodes (label `ConfigProperty`): non-secret configuration properties read from
  `application.properties`/`.yaml`/`.yml`. Properties: `key`, `value` (absent when the key looks
  secret-like — `password`, `username`, `credential`, `secret`, `token`, `apikey`, `api-key`,
  `private-key` are never projected, key or value), `resolved` (`false` for an unexpanded
  `${...}` placeholder), `appId`, `sourceFile`.
- PersistenceUnit nodes (label `PersistenceUnit`): `appId`, `provider`, `transactionType`,
  `jtaDataSource`, `nonJtaDataSource`, `managedClasses`, `mappingFiles`,
  `unresolvedPlaceholders`, and normalized descriptor evidence. Standard
  `META-INF/persistence.xml` files are the declaration source.
- DataSource nodes (label `DataSource`): `appId`, `jndiName`, `aliases`, `driver`,
  sanitized `endpoint`, `databaseKind`, `declarationKind`, and `unresolved`. Sources include
  `@Resource`, `@DataSourceDefinition`, Spring datasource configuration, Java EE resource refs,
  and project-local WildFly `standalone.xml`, `domain.xml`, or `*-ds.xml` descriptors.
  Passwords, usernames, credential-store expressions, URL user-info, query parameters, and
  semicolon connection properties are never projected. A reference without a matching
  declaration remains a queryable `unresolved=true` datasource instead of gaining a fabricated
  database target.
- PersistenceOperation nodes (label `PersistenceOperation`): method-local `EntityManager`
  operations with `componentId`, `methodName`, `methodSignature`, `operation`, `entityType`,
  `argumentName`, and `persistenceUnitName` plus invocation evidence.
- TransactionBoundary nodes (label `TransactionBoundary`): effective Spring, Jakarta/Javax,
  Quarkus, or EJB method policies. Properties include `framework`, normalized `policy`,
  `nativePolicy`, `readOnly`, `isolation`, `rollbackRules`, `declarationLevel`, `defaulted`,
  `programmatic`, and visible `limitations`.
- DataFlowPath nodes (label `DataFlowPath`): `entrypointId`, `trackedParam`,
  `stepCount`, `sinkCount`, and `truncated` if not all code could be followed.
- DataFlowSink nodes (label `DataFlowSink`): `sinkKind` (`persistence`, `messaging`,
  `http-outbound`, `event-bus`, `store`, `file-outbound`, `object-storage`, `unknown`),
  `pathId`, `componentId`, `method` (callee method name for outbound sinks, e.g.
  `writeString`; call site method for non-outbound sinks), `fieldName`,
  `fieldOwnerComponentId`, `channel`, `broker`, `topic`, `topicPropertyKey`,
  `payloadType`, `entityType`, `persistenceUnitName`, `repositoryOperation`, `linkEvidence`, and
  `calleeQualifiedName` (fully-qualified declaring type of the outbound callee, e.g.
  `java.nio.file.Files`; absent for non-outbound kinds).
- DataFlowNode nodes (label `DataFlowNode`): branch-aware topology vertices inside a
  `DataFlowPath`. Properties: `pathId`, `flowNodeId`, `nodeKind` (`root`, `method`,
  `branch`, `sink`, etc.), `componentId`, `componentName`, `method`, `localName`,
  `sourceFile`, `sourceLine`, `derivedFrom`, and `confidence`.
- DataFlowBranch nodes (label `DataFlowBranch`): control-flow branch metadata inside a
  `DataFlowPath`. Properties: `pathId`, `branchId`, `branchKind`, `sourceFile`,
  `sourceLine`, `derivedFrom`, and `confidence`.
- DataFlowBranchArm nodes (label `DataFlowBranchArm`): labelled branch arms such as
  `then`, `else`, or `case:*`. Properties: `pathId`, `branchId`, `branchArmId`,
  `label`, and `entryNodeId`.
- RuntimeFlow and RuntimeFlowStep nodes (labels `RuntimeFlow`, `RuntimeFlowStep`):
  internal call-trace scaffolding generated from runtime-flow inference. They are
  queryable through `query_architecture_graph` and dedicated runtime-flow tools,
  but public graph exports omit them from `snapshot.nodes`; source-level
  components, entrypoints, call edges, and data-flow paths carry the visual
  semantics instead.
- PipelineChain nodes (label `PipelineChain`): one internal graph vertex per end-to-end pipeline
  produced by stitching typed workflow links forward across entrypoint
  boundaries. Properties: `segmentCount`, `rootEntrypointId`, `linkKinds`
  (comma-separated handoff kinds in traversal order, e.g. `store,messaging`) and `limited=true` if more chains
  start at the root entrypoint than are recorded.
  These nodes are queryable through `query_architecture_graph`, but public graph
  exports move them into `projections.pipelines` rather than serializing them as
  ordinary `snapshot.nodes`.
- Dependency edges: `kind`, `derivedFrom`, `confidence`, `isRuntimeRelevant`,
  `isCondensable`, `isCrossModule`, `fromModule`, `toModule`, `weight`.
- State edges: `WRITES_STATE` / `READS_STATE` carry `fieldName`,
  `fieldOwnerComponentId`, `method`, and `accessKind`; `STATE_HANDOFF` carries
  `fieldName`, `fieldOwnerComponentId`, `writerMethod`, `readerMethod`, and
  `confidence`.

Edge labels:

- `OWNS` — Application → Component
- `STARTS_AT` — Entrypoint → Component
- `EXPOSES` — Interface → Component. Public viewer exports retain this for
  non-REST interfaces such as messaging channels; REST interface duplicates are
  omitted with their `rest_endpoint` interface nodes.
- `CONTAINS` — inferred Container → Component grouping edge. Queryable via
  `query_architecture_graph`; public viewer exports omit it from `snapshot.edges`
  because it is a synthetic grouping helper rather than source-level behavior.
- `DEPLOYS` — Deployment → Application
- `DECLARES_PERSISTENCE_UNIT` — Application → PersistenceUnit
- `DECLARES_TRANSACTION_CONFIG` — Application → unresolved TransactionBoundary XML evidence
- `USES_PERSISTENCE_UNIT` — Component (or Application) → PersistenceUnit. Source annotations
  such as `@PersistenceContext(unitName=...)` carry their own evidence.
- `USES_DATASOURCE` — PersistenceUnit, Component, or Application → DataSource. JNDI aliases are
  matched after normalizing `java:/`, `java:jboss/`, and `java:comp/env/` prefixes.
- `MANAGES_ENTITY` — PersistenceUnit → Component (`ENTITY`) for explicitly listed managed classes.
- `CONNECTS_TO` — DataSource → ExternalSystem (`DATABASE`) only when a safe non-secret endpoint
  can be derived.
- `CONFIGURED_BY` — ExternalSystem → ConfigProperty, when a REST client's `configKey` resolves
  to a discovered base-URL property.
- `PERFORMS_PERSISTENCE_OPERATION` — Component → PersistenceOperation
- `OPERATES_ON_ENTITY` — PersistenceOperation → entity Component
- `HAS_TRANSACTION_BOUNDARY` — Component → TransactionBoundary
- `GOVERNS_OPERATION` — TransactionBoundary → PersistenceOperation for the same method signature
- `USES_TRANSACTION_POLICY` — Entrypoint → effective TransactionBoundary
- `DEPENDS_ON` — Component → Component (or Component → ExternalSystem). `origins` lists how the
  source uses the target; see `get_component_dependencies`. For Kotlin, `derivedFrom` is
  `kotlin-analysis` if the compiler identified the target, `kotlin-inferred` if its only candidate
  does not fit completely, and `name-match` if another indexed project merely has a component of the
  imported name. `resolution` is present only if the target is uncertain: `inferred`, `ambiguous` or
  `unresolved`.
- `USES_EXTERNAL_TYPE` — Component → ExternalType, with `origins`
- `CALLS` — Component → Component method-call evidence from source invocations.
  Properties include `fromMethod`, `toMethod`, `callKind`, `receiverEvidence`,
  `receiverLocalName`, `receiverConfidence`, `receiverExpansionCapped`,
  `paramMapping`, `resolvedLiteralArgs`, `syntheticParamMappings`, `assignedToVar`,
  `returnsTracked`, `killedTrackedNames`, `resolution`, `dispatch` and `execution`.
  `resolution` is `resolved` if the target is known, `inferred` if it is an assumption and `ambiguous`
  if several overloads fit. The latter two carry `ambiguous=true`. Workflow, runtime-flow and
  data-flow analysis never follow them; `paths` and `impacted_by` do with `includeInferred`.
  `dispatch=interface` marks a call from Kotlin to an interface method. Edges with
  `dispatch=implementation` lead from there, or from an abstract method, to the implementations. As in Java they are
  `resolved` with `receiverEvidence=small-polymorphic-expansion` if the implementation is a component: annotated in
  a module that uses Spring, Quarkus or Java EE, or any type in other modules. If none is, one to five
  implementations are listed as `inferred` (one) or `ambiguous`, for review only. If the interface itself is no
  component, the edges start at the caller. Not covered are overrides of an `open` method that has code itself.
  Technical method names are `<init>` for constructors and initializers, `<get-x>` and `<set-x>` for
  code that runs when a Kotlin property is used, and `name$lambda1` for a lambda that is kept for
  later. Passing it on does not run it; see `execution`.
  `execution` is only present if a Kotlin callee does not simply run in the caller's place:
  `suspending` (the caller waits and may be suspended), `composed` (Compose runs it to describe the screen) or `launched` (it runs on its own, for example in
  `scope.launch`). A direct call and a launched one between the same methods are two edges.
  `fromCallable` and `toCallable` identify the exact methods, for example
  `shop|com.example.Pricing#price(java.lang.String)`: module, owner, name and erased
  parameter types. Filter by them to tell overloads apart, or by `toMethod` to find all
  overloads of a name. `toCallable` is absent when the target is not declared in the
  workspace or several overloads fit. One edge stands for all calls between two methods in
  the same branch arm. `callSiteLines` lists their lines if there is more than one.
  Entrypoint nodes carry the same identity as `callable`.
  Object-flow-derived receiver evidence is source-based where possible. The
  medium-confidence `accessor-state-owner` evidence records collection-state
  access such as `store().cache().put(...)`. The low-confidence
  `accessor-name-fallback` evidence records unresolved accessor chains that only
  matched by project method name; these edges carry `ambiguous=true`, are
  queryable for review, and are not followed by default workflow traversal.
- `REGISTERS` — Component → Component. Kotlin code hands a function to something that may run it later
  or never. Same properties as `CALLS`; `execution` is `registered` (kept by a library, by code outside the
  workspace or in a property), `deferred` (runs if the result is used, such as `flow { }` or `lazy`) or
  `collected` (runs for each value of a stream). It is not a call: no workflow, runtime flow, use case, data
  flow or reachability follows it, and `paths` and `impacted_by` only do with `includeInferred`.
- `WRITES_STATE` — Component → Component declaring the shared-state field
- `READS_STATE` — Component → Component declaring the shared-state field
- `STATE_HANDOFF` — writer Component → reader Component when a write and read touch
  the same `(fieldOwnerComponentId, fieldName)` shared state. This makes
  consumer/cache/scheduler handoffs queryable without matching field names manually.
- `STARTED_BY` / `HAS_STEP` / `VISITS` — internal RuntimeFlow / RuntimeFlowStep
  relationships. Queryable via `query_architecture_graph`; public viewer exports
  omit them from `snapshot.edges` because they are trace scaffolding rather than
  source-level behavior.
- `ORIGINATES` — Entrypoint → DataFlowPath (carries `trackedParam`)
- `REACHES` — DataFlowPath → DataFlowSink (carries `sinkKind`)
- `HAS_FLOW_NODE` — DataFlowPath → DataFlowNode topology vertex (carries `nodeKind`)
- `FLOW_EDGE` — DataFlowNode → DataFlowNode branch-aware topology edge. Carries
  `edgeKind`, `branchId`, `branchArmId`, and `label`.
- `HAS_BRANCH` — DataFlowPath → DataFlowBranch (carries `branchKind`)
- `HAS_BRANCH_ARM` — DataFlowBranch → DataFlowBranchArm (carries `label`)
- `ARM_STARTS_AT` — DataFlowBranchArm → DataFlowNode first reached by that branch arm
- `REACHES_NODE` — DataFlowNode (`sink`) → DataFlowSink, bridging topology sink nodes
  to classified sink metadata.
- `ON_FIELD` — DataFlowSink (`store`) → Component (the field's declaring component;
  carries `fieldName`)
- `AT_COMPONENT` — DataFlowSink (non-`store`) → Component (carries `method`)
- `LINKS_TO` — DataFlowSink (`store` | `messaging` | `event-bus`) → DataFlowPath
  downstream. Always carries `linkKind` (= the sink kind). STORE links additionally
  carry `viaField` and `fieldOwnerComponentId`; MESSAGING / EVENT_BUS links carry
  `viaChannel`. This is how cross-entrypoint pipelines (consumer → cache → scheduler
  → channel → consumer) are made explicit in the graph.
- `WORKFLOW_LINK` — DataFlowPath → DataFlowPath canonical workflow continuation
  edge produced by the shared workflow linker. Properties include `kind`
  (`MESSAGING`, `EVENT_BUS`, `STATE_HANDOFF`, `PERSISTENCE_HANDOFF`), `confidence`,
  `fromEntrypointId`, `toEntrypointId`, and where applicable `channel` / `viaChannel`
  or `fieldName` / `viaField` / `fieldOwnerComponentId`. `PERSISTENCE_HANDOFF` links
  additionally carry `entityType`, `repositoryOperation`, and `evidence`. Prefer this
  over reconstructing pipelines from raw `DataFlowSink.linkedPathIds`.
- `HAS_SEGMENT` — internal PipelineChain → DataFlowPath helper edge, one edge per segment. Carries
  `segmentIndex` (0-based traversal order). For non-root segments it also carries
  `linkKind`, `incomingSinkId` (the upstream `DataFlowSink` vertex that bridged into
  this segment), and either `viaField` + `fieldOwnerComponentId` (STORE handoff) or
  `viaChannel` (MESSAGING / EVENT_BUS handoff). Together with `WORKFLOW_LINK` and
  lower-level `LINKS_TO` sink edges, this lets a graph consumer reconstruct the full
  chain without calling `render_pipeline`. Public graph exports omit this helper edge
  from `snapshot.edges` and expose equivalent segment metadata under
  `projections.pipelines`.

Example — graph summary:

```json
{ "action": "summary" }
```

Example — find all repository components:

```json
{ "action": "find_nodes", "label": "Component", "filters": { "componentType": "REPOSITORY" } }
```

Example — find what is impacted if OrderRepository changes:

```json
{ "action": "impacted_by", "nodeId": "com.example.repository.OrderRepository", "maxDepth": 4 }
```

Example — list canonical workflow continuations between data-flow paths:

```json
{ "action": "find_edges", "label": "WORKFLOW_LINK" }
```

Example — list raw sink-to-path pipeline links (consumer store → producer/scheduler path):

```json
{ "action": "find_edges", "label": "LINKS_TO" }
```

Example — find every pipeline chain that crosses a messaging boundary:

```json
{ "action": "find_edges", "label": "HAS_SEGMENT", "filters": { "linkKind": "messaging" } }
```

Example — list component-level shared-state handoffs:

```json
{ "action": "find_edges", "label": "STATE_HANDOFF" }
```

Example — find workflow-relevant components while excluding utility noise:

```json
{ "action": "find_nodes", "label": "Component", "filters": { "workflowRelevant": "true", "noiseScore": "<4" } }
```

When reviewing generated graph POC docs, treat the "High Signal Components" section as
a ranked starting point, not a complete architecture map. It sorts workflow- and
business-relevant components ahead of supporting infrastructure, then uses
`architecturalWeight` as a secondary signal.

Example — list all materialised pipeline chains (one node per chain):

```json
{ "action": "find_nodes", "label": "PipelineChain" }
```

Example — walk a single chain from its root: take the chain node, follow
`HAS_SEGMENT` edges in `segmentIndex` order; for each non-root segment the edge
property `incomingSinkId` points at the upstream `DataFlowSink` vertex (which is
already wired with `REACHES` / `ON_FIELD` / `AT_COMPONENT` / `LINKS_TO` edges).
For direct continuation queries, prefer `WORKFLOW_LINK` edges between `DataFlowPath`
vertices. This is the same data `render_pipeline` consumes — so a graph-only client gets
parity with the tool, including the boundary kind and channel/field metadata.

Example — find every messaging entrypoint bound to an in-memory channel:

```json
{ "action": "find_nodes", "label": "Interface", "filters": { "broker": "IN_MEMORY" } }
```

## `answer_architecture_question`

Answer one stable maintenance-question family directly from graph evidence. This tool is a
question-oriented view over `GraphQuery`; it does not access the discarded extraction model.
Accepts either a typed `family` selector or a natural-language `question` — an explicit `family`
always takes precedence when both are given.

Arguments:

- `family`: `persistence_destination`, `consumer_context`, `impact`, `transaction_context`,
  `endpoint_context`, `messaging_flow`, `state_lifecycle`, `scheduled_workflow`,
  `external_integration_context`, `configuration_context`, or `relationship`.
- `question`: natural-language question. When `family` is omitted, a deterministic keyword-based
  planner infers the intent and subject; unrecognized wording returns `status: "unsupported"`
  rather than a fabricated answer, and wording that ties between two intents returns
  `status: "needs-clarification"` with `clarifications` options instead of guessing.
- `entrypoint`: entrypoint ID, name, or `METHOD /path` selector.
- `component`: component simple name or qualified ID.
- `query`: persistence operation/entity or component query.
- `param`: tracked entrypoint parameter for persistence questions.
- `method`: optional method filter for component transaction questions.
- `field`: shared-state field name for `state_lifecycle` questions.
- `target`: second subject for `relationship` path questions.
- `maxDepth`: impact/reverse-endpoint traversal depth, default `4`.

Lists are cut at 256 entries, and impact `evidenceChains` at 50. A cut answer is never `resolved`:
`unresolved` then contains `result-limit-reached:<list>:<count>`; use `query_architecture_graph` with
a larger `limit`, or its `paths` action for further evidence, to get the rest.

All families return the common structured envelope:

```json
{
  "family": "impact",
  "status": "resolved",
  "request": {},
  "interpretation": {},
  "queryPlan": [],
  "subject": {},
  "answer": {},
  "evidenceChain": [],
  "unresolved": [],
  "ambiguous": [],
  "clarifications": [],
  "suggestedQuestions": []
}
```

`status` is `partial` whenever expected configuration or topology cannot be resolved,
`ambiguous` whenever the subject or evidence is not unique, `needs-clarification` when a
`question` input's intent (or extracted subject) can't be confidently narrowed to one candidate,
and `unsupported` when `question` wording doesn't match any known intent. All four are successful
answers, not tool errors. `interpretation` (populated whenever `question` was supplied) reports
the inferred `intent`, `confidence`, `subjectCandidates`, and the original `rawQuestion`.
`queryPlan` lists the graph operations the answerer performed, in order. Family-specific `answer`
contracts are:

- persistence destination: `origins`, `transformations`, `operations`, and `destinations`, where
  each destination includes entity, persistence unit, datasource, external system, and evidence
  chain when known;
- consumer context: `inboundBinding`, `upstream`, and `downstream`;
- impact: nodes grouped into `entrypoints`, `workflows`, `persistence`,
  `externalIntegrations`, and `components`, plus `evidenceChains`;
- transaction context: `policies`, `scopeTransitions`, `governedCalls`, and `caveats`;
- endpoint context: `mode` (`forward` or `reverse`); forward mode returns `inbound`,
  `owningComponent`, `runtimeCalls`, `dataFlowSinks`, `transactionTransitions`, and
  `outboundCalls` for a given entrypoint (missing security/response-schema facts are always
  reported in `unresolved`, since ArchLens doesn't model them); reverse mode returns
  `affectedEntrypoints` (REST/SSE/WebSocket/gRPC entrypoints that transitively reach the given
  component) and `otherEntrypoints` (non-REST-typed callers, reported but not hidden);
- messaging flow: `channel`, `broker`, `topic`, `producers` (producer-typed entrypoints),
  `producerSinks` (non-entrypoint producer sites, e.g. a bare `KafkaTemplate.send` call),
  `consumers`, and `downstreamSinks`;
- state lifecycle: `writers`, `readers`, and `handoffs` for a shared-state field, resolved
  directly from `WRITES_STATE`/`READS_STATE`/`STATE_HANDOFF` edges;
- scheduled workflow: `triggerEvidence` (`kind` + raw `expression`, when the scheduler
  annotation declared one), `runtimeCalls`, `stateReads`, `stateWrites`, and
  `messagingAndExternalSinks`;
- external integration context: `configuredDestination` (the resolved base-URL `ConfigProperty`,
  when known), `dataSentReceived` (currently always unmodeled), `callers`, and
  `replacementImpact`;
- configuration context: `declarations` (matching `ConfigProperty` nodes, secrets never
  projected) and `usages` (nodes connected via `CONFIGURED_BY`);
- relationship: a generic `neighborhood` (grouped by label) and, when a second `target` subject
  is given, `paths` between the two — for questions that don't need a specialized contract.

Examples:

```json
{
  "family": "persistence_destination",
  "entrypoint": "POST /api/orders/{id}",
  "param": "id"
}
```

```json
{ "question": "What happens on POST /api/orders/{id}?" }
```

```json
{ "question": "Which endpoints call OrderRepository?" }
```

```json
{ "question": "Who publishes the orders.created topic?" }
```

```json
{ "family": "configuration_context", "query": "quarkus.rest-client.billing.url" }
```

## `compile_architecture_question_to_okf`

Create or refresh one project-local OKF investigation concept from a reviewed architecture-question
answer. This is deliberately an explicit second call: first call
`answer_architecture_question`, review its `structuredContent`, then pass that exact structured
result as `result` to this tool. Do not compile automatically as part of answering the question.

Arguments:

- `result`: required object; the exact `structuredContent` returned by
  `answer_architecture_question`, including its normalized `request` object.
- `projectPath`: optional indexed project root. It is inferred when exactly one project root was
  indexed; it is required when multiple roots were indexed and must exactly match one of them.
- `bundlePath`: optional project-relative output directory; default `docs/agent-wiki`. Symbolic
  links inside it may not lead out of it.
- `templatePath`: optional project-relative custom template. It must be an existing regular file
  contained in the selected project; absolute paths, traversal outside the project, and symlinks
  escaping the project are rejected. When omitted, the compiler uses its built-in template.
- `allowOverwrite`: optional boolean, default `false`. It authorizes refreshing an existing
  ArchLens-generated concept only after a prior `overwrite-required` response.

`resolved`, `partial`, and `ambiguous` answers are accepted. `partial` and `ambiguous` remain
durable knowledge and preserve their warnings. `unsupported` and `needs-clarification` are not
compilable.

The compiler derives a stable semantic key from the normalized `family` and `request`, independent
of presentation wording. The generated concept lives below
`investigations/<family>/<subject>-<12-hex-suffix>.md`, where the 12-hex suffix is the leading
portion of that semantic key.

The structured result has `status` `created`, `updated`, or `overwrite-required`, plus
`conceptPath`, `indexPath`, `logPath`, `semanticKey`, `family`, `answerStatus`, and `warnings`.
`overwrite-required` makes no write: review the target, obtain explicit authorization, and retry
with `allowOverwrite: true`. Existing non-generated concepts, or generated concepts with a
different semantic key, are never overwritten.

Output follows [OKF v0.3](https://github.com/open-knowledge-format/open-knowledge-format/blob/main/SPEC.md).
ArchLens's own frontmatter keys are `x-archlens-family`, `x-archlens-status`,
`x-archlens-semantic-key`, `x-archlens-project-path`, and `x-archlens-generated`. The older
`archlens_*` names are still read and are renamed on refresh. A new bundle declares
`okf_version: "0.3"`; an existing bundle keeps its declaration, and one without any declares `0.2`
so its root-relative paths keep their fallback.
This is a one-way change: ArchLens 2.x does not recognize concepts written with the new keys and
refuses to refresh them.

A refresh merges into the existing concept:

- Keys ArchLens does not own (`verified`, `sources`, your own keys, comments) are kept verbatim,
  as are curated `type`, `title`, `description`, `resource`, and `tags`.
- If the body and answer status are unchanged, `generated` and `status` are kept too; only
  `stale_after` and ArchLens's own metadata move.
- If either changed, the body is replaced, `generated` is updated, and `status` returns to `draft`
  (a `deprecated` concept stays deprecated). An earlier verification then remains as history and
  a warning asks for a new review. The body is generated: hand edits to it are replaced.

Example — pass the prior tool's reviewed `structuredContent` verbatim as `result`:

```json
{
  "result": {
    "family": "impact",
    "status": "partial",
    "request": { "component": "OrderRepository", "maxDepth": 4 },
    "interpretation": {},
    "queryPlan": [],
    "subject": {},
    "answer": {},
    "evidenceChain": [],
    "unresolved": ["Runtime deployment metadata is unavailable"],
    "ambiguous": [],
    "clarifications": [],
    "suggestedQuestions": []
  },
  "projectPath": "/workspace/orders"
}
```

## `export_architecture_docs`

Write Markdown architecture documentation with MCP-generated Mermaid diagrams.

For this repository's checked-in `docs/ARCHITECTURE.md`, run `python3 scripts/self-doc.py`.
It rebuilds compiled templates and postprocesses large flowcharts into smaller diagrams that
fit hosted Mermaid text/edge limits, retaining all dependencies. The raw tool export does not
partition diagrams. Shared Mermaid escaping protects C4 keywords in component names from
being mistaken for a C4 diagram declaration.

Arguments:

- `outputPath` string, optional. Default `docs/GENERATED_ARCHITECTURE.md`.
  A symbolic link may not lead out of the working directory, an indexed application or a Git
  checkout that the path passes through.
- `focusComponent` string, optional. Component used for the dependency slice.
  Default `McpServer`.

---

## `export_graph_architecture_poc`

Write a graph-centric architecture POC document that includes graph labels, node and edge
property catalogs, high-signal component lists, cross-module dependency slices, and graph
query examples.

Arguments:

- `outputPath` string, optional. Default `docs/SOURCE_ARCHITECTURE_POC.md`.
  A symbolic link may not lead out of the working directory, an indexed application or a Git
  checkout that the path passes through.
- `focusComponent` string, optional. Component used for the graph focus slice.
  Default `McpServer`.


---

## `export_graph_data`

Write architecture graph export JSON for standalone visual graph viewers.
This is the preferred export for interactive graph debugging UIs because it keeps
the MCP server responsible for source-derived data and leaves rendering,
filtering, layout, and interaction to a frontend.

The JSON shape is:

- `snapshot.metadata`: total and included node/edge counts, truncation flag,
  node/edge label counts, and the number of `omitted` nodes by label.
- `snapshot.nodes`: public graph nodes with `id`, `label`, `name`, and
  `properties`. Internal/helper nodes such as `PipelineChain`, inferred
  `Container` layer buckets, `RuntimeFlow`, and `RuntimeFlowStep` are omitted
  from the exported snapshot. REST `Interface` nodes are also omitted because
  `Entrypoint` nodes already expose the same HTTP route semantics; non-REST
  interfaces remain public.
- `snapshot.edges`: public graph edges with `fromId`, `toId`, `label`, and
  `properties`. Internal/helper edges such as `HAS_SEGMENT`, inferred
  `CONTAINS` grouping edges, `STARTED_BY`, `HAS_STEP`, and `VISITS` are omitted
  from the exported snapshot.
- `projections.pipelines`: viewer-ready pipeline summaries derived in the graph
  cache layer. Each entry keeps the synthetic chain ID as projection metadata and
  includes human-facing titles, segment titles, segment node IDs, and the node/edge
  IDs to render for a focused pipeline slice. Segment `endNodeIds` are the primary
  handoff endpoints to the next pipeline segment.
- `generatedAt`: export timestamp.

Arguments:

- `outputPath` string, optional. Default `docs/GRAPH_DATA.json`.
  A symbolic link may not lead out of the working directory, an indexed application or a Git
  checkout that the path passes through.
- `limit` integer, optional. Maximum graph nodes to export. Without it, all nodes are exported, however large
  the graph is.

With a `limit`, no node is exported without what it belongs to: an entrypoint comes with its component, a data flow with its
entrypoint and all its sinks, a sink with its component, and a message with its sender and receiver. The steps of a
data flow (`DataFlowStep`, `DataFlowNode`, `DataFlowBranch`, `DataFlowBranchArm`) are added last, and completely
or not at all. If something is left out, the answer says how many nodes of which
type (`omittedNodeCount`, `truncated`), and so do `snapshot.metadata.omitted` and the viewer.

---

## `export_graph_viewer`

Write a single HTML file for visually debugging the detected architecture graph. It is the viewer app from
`viewer/` with the same payload as `export_graph_data` embedded: the raw snapshot plus any viewer-ready
projections. The file contains everything it needs, so it works offline. The page itself is about 0.7 MB. The
graph in it is compressed: 17,000 nodes take about 1.3 MB instead of 33 MB. Opening it needs a browser from 2023
or later.

It has pipelines, quick views, filters, search, neighborhoods and raw property inspection. One line stands for
all edges of the same kind between two nodes; hovering or clicking it lists them. A dashed line is uncertain
(`ambiguous=true`, or a `resolution` other than `resolved`). An orange line is code that does not run as part of
its caller (`execution` is `launched`, `registered`, `deferred` or `collected`). Edges from a node to itself are
only drawn if they are dashed or orange.

Arguments:

- `outputPath` string, optional. Default `docs/GRAPH_VIEWER.html`.
  A symbolic link may not lead out of the working directory, an indexed application or a Git
  checkout that the path passes through.
- `limit` integer, optional. As for `export_graph_data`: without it, all nodes are exported.

---

## `render_architecture_view`

Render a projection-first architecture view from the indexed graph.

This tool does not create new architecture facts. It selects and groups facts already
present in `ArchitectureModel` and `ArchitectureGraph`.

Arguments:

- `app` string, optional. Application name or id.
- `view` string, optional. View kind. Currently `component`.
- `maxNodes` integer, optional. Maximum selected component nodes. Default `500`.
  About `20` gives a diagram that people can read; the most relevant components come first.
- `includeExternalTypes` boolean, optional. Add the types of supplied libraries that the selected
  components use. Default `false`.

Use this before asking an agent to manually create C4-style diagrams. The view
prioritizes `workflowRelevant`, `businessRelevant`, `workflowBridgeScore`,
`STATE_HANDOFF`, entrypoint-adjacent components, repositories, schedulers, brokers,
clients, and external systems. Utility-only fan-in is treated as supporting detail.

---

## `export_likec4_model`

Export a projection of the indexed architecture graph as LikeC4-style text.

This is an interoperability/export tool, not the canonical source of truth. The MCP
graph remains the source-derived model. LikeC4 output is a projection that can be
loaded into LikeC4 tooling or used as LLM context.

Arguments:

- `app` string, optional. Application name or id. For `view=workspace`, scopes the
  exported workspace when graph ownership evidence can associate nodes with that app.
- `view` string, optional. View kind. Default `workspace`.
  - `workspace` exports a starter LikeC4 workspace with base elements, relationships,
    and `context`, `container`, and `component` views.
  - `component` exports the focused component projection.
- `maxNodes` integer, optional. Maximum detailed component view nodes. Default `18`.

Stable LikeC4 identifiers are derived from architecture graph ids. Display names are
labels only and should not be treated as stable references. Export warnings are emitted
as LikeC4 comments in the generated text.
