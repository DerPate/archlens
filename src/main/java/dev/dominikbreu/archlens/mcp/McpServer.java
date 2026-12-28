package dev.dominikbreu.archlens.mcp;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.extractor.IndexRun;
import dev.dominikbreu.archlens.extractor.kotlin.KotlinWorker;
import dev.dominikbreu.archlens.mcp.tools.*;
import dev.dominikbreu.archlens.renderer.MermaidDialect;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.SequencedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** Stdio MCP server exposing architecture-analysis tools via the official MCP Java SDK. */
public class McpServer {
    /** Server version advertised during MCP initialization, or {@code unknown} when metadata cannot be read. */
    public static final String SERVER_VERSION = loadVersion();

    /** Loads the version from packaged Maven metadata, bundled POM, or the working-directory POM. */
    private static String loadVersion() {
        // Packaged JAR: pom.properties written by Maven at package time
        try (InputStream in = McpServer.class.getResourceAsStream(
                "/META-INF/maven/dev.dominikbreu.archlens/archlens/pom.properties")) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String v = props.getProperty("version");
                if (v != null && !v.isBlank()) return v;
            }
        } catch (IOException ignored) {
        }
        // IDE / test classpath: parse pom.xml from working directory
        try (InputStream in = McpServer.class.getResourceAsStream("/pom.xml")) {
            if (in != null) return new MavenXpp3Reader().read(in).getVersion();
        } catch (IOException | org.codehaus.plexus.util.xml.pull.XmlPullParserException ignored) {
        }
        try (InputStream in = new java.io.FileInputStream("pom.xml")) {
            return new MavenXpp3Reader().read(in).getVersion();
        } catch (IOException | org.codehaus.plexus.util.xml.pull.XmlPullParserException ignored) {
        }
        return "unknown";
    }

    private static final Logger LOG = LoggerFactory.getLogger(McpServer.class);

    private final ModelCache cache;
    private final IndexWorkspaceTool indexTool;
    private final GetIndexDiagnosticsTool diagnosticsTool;
    private final ListAppsTool listAppsTool;
    private final FindEntrypointsTool entrypointsTool;
    private final FindComponentsTool componentsTool;
    private final GetComponentDependenciesTool dependenciesTool;
    private final InferContainersTool containersTool;
    private final RenderMermaidFlowchartTool flowchartTool;
    private final CallFlowTool callFlowTool;
    private final RenderSourceOverviewTool sourceOverviewTool;
    private final RenderDependencyMapTool dependencyMapTool;
    private final RenderComponentDependencyDiagramTool dependencyDiagramTool;
    private final ExportArchitectureDocsTool exportDocsTool;
    private final ExportGraphArchitecturePocTool exportGraphPocTool;
    private final ExportGraphDataTool exportGraphDataTool;
    private final ExportGraphViewerTool exportGraphViewerTool;
    private final QueryArchitectureGraphTool graphTool;
    private final AnswerArchitectureQuestionTool architectureQuestionTool;
    private final CompileArchitectureQuestionToOkfTool compileQuestionToOkfTool;
    private final DetectUseCasesTool detectUseCasesTool;
    private final TraceDataFlowTool traceDataFlowTool;
    private final RenderUseCaseTimelineTool useCaseTimelineTool;
    private final RenderPipelineTool pipelineTool;
    private final RenderArchitectureViewTool renderArchitectureViewTool;
    private final ExportLikeC4ModelTool exportLikeC4ModelTool;

    /** JSON Schema string type name. */
    private static final String TYPE_STRING = "string";

    /** JSON Schema integer type name. */
    private static final String TYPE_INTEGER = "integer";

    /** JSON Schema boolean type name. */
    private static final String TYPE_BOOLEAN = "boolean";

    /** Shared application-filter argument name. */
    private static final String APP_ID = "appId";

    /** Shared application-filter argument description. */
    private static final String APP_ID_DESCRIPTION = "Filter by app ID (partial match)";

    /** Shared serialized-entrypoint argument name. */
    private static final String ENTRYPOINT_ID = "entrypointId";

    /** Shared human-readable entrypoint selector name. */
    private static final String ENTRYPOINT_NAME = "entrypointName";

    /** Shared workspace-selector argument name. */
    private static final String WORKSPACE_ID = "workspaceId";

    /** Shared snapshot-selector argument name. */
    private static final String SNAPSHOT_ID = "snapshotId";

    /** Shared language-filter argument name. */
    private static final String LANGUAGE = "language";

    /** The call being answered, for tools that report progress or can be cancelled. */
    private static final ScopedValue<IndexRun> CURRENT_RUN = ScopedValue.newInstance();

    /** Shared traversal-depth argument name. */
    private static final String MAX_DEPTH = "maxDepth";

    /** Shared component-focus argument name. */
    private static final String FOCUS_COMPONENT = "focusComponent";

    /** Shared projection node-limit argument name. */
    private static final String MAX_NODES = "maxNodes";

    /** Shared prompt description for an application selector. */
    private static final String APP_NAME_OR_ID = "Application name or id";

    /** Creates the server with the default extractor, cache, and tool registry. */
    public McpServer() {
        this(new ModelCache());
    }

    McpServer(ModelCache cache) {
        this.cache = cache;
        ArchitectureExtractor extractor = new ArchitectureExtractor(KotlinWorker.embedded());

        this.indexTool = new IndexWorkspaceTool(extractor, cache, SERVER_VERSION);
        this.diagnosticsTool = new GetIndexDiagnosticsTool(cache);
        this.listAppsTool = new ListAppsTool(cache);
        this.entrypointsTool = new FindEntrypointsTool(cache);
        this.componentsTool = new FindComponentsTool(cache);
        this.dependenciesTool = new GetComponentDependenciesTool(cache);
        this.containersTool = new InferContainersTool(cache);
        MermaidDialect mermaidDialect = Boolean.parseBoolean(System.getenv("ARCHLENS_MCP_EXPERIMENTAL_C4"))
                ? MermaidDialect.C4
                : MermaidDialect.UNIVERSAL;
        this.flowchartTool = new RenderMermaidFlowchartTool(cache, mermaidDialect);
        this.callFlowTool = new CallFlowTool(cache);
        this.sourceOverviewTool = new RenderSourceOverviewTool(cache);
        this.dependencyMapTool = new RenderDependencyMapTool(cache);
        this.dependencyDiagramTool = new RenderComponentDependencyDiagramTool(cache);
        this.exportDocsTool = new ExportArchitectureDocsTool(cache);
        this.exportGraphPocTool = new ExportGraphArchitecturePocTool(cache);
        this.exportGraphDataTool = new ExportGraphDataTool(cache);
        this.exportGraphViewerTool = new ExportGraphViewerTool(cache);
        this.graphTool = new QueryArchitectureGraphTool(cache);
        this.architectureQuestionTool = new AnswerArchitectureQuestionTool(cache);
        this.compileQuestionToOkfTool = new CompileArchitectureQuestionToOkfTool(cache);
        this.detectUseCasesTool = new DetectUseCasesTool(cache);
        this.traceDataFlowTool = new TraceDataFlowTool(cache);
        this.useCaseTimelineTool = new RenderUseCaseTimelineTool(cache);
        this.pipelineTool = new RenderPipelineTool(cache);
        this.renderArchitectureViewTool = new RenderArchitectureViewTool(cache);
        this.exportLikeC4ModelTool = new ExportLikeC4ModelTool(cache);
    }

    /**
     * Starts the MCP server on stdio.
     *
     * <p>Tool calls run one at a time, in arrival order, so a query sent after {@code index_workspace}
     * sees its result and no two tools touch the cache or an output bundle at once. They run off the
     * transport's reader thread, which keeps {@code ping} responsive during a long index and lets a client
     * cancel it.
     */
    public void run() {
        ToolCalls calls = new ToolCalls();
        StdioServerTransportProvider transport =
                new StdioServerTransportProvider(McpJsonDefaults.getMapper(), calls.observe(System.in), System.out);
        // The SDK's sync server hands calls to a thread pool, which loses their order.
        Scheduler toolThread = Schedulers.newSingle("archlens-tools", true);

        io.modelcontextprotocol.server.McpServer.async(transport)
                .serverInfo("archlens", SERVER_VERSION)
                .capabilities(McpSchema.ServerCapabilities.builder()
                        .prompts(false)
                        .tools(false)
                        .build())
                .tools(buildToolSpecifications().stream()
                        .map(spec -> runOn(toolThread, calls, spec))
                        .toList())
                .prompts(buildPromptSpecifications().stream()
                        .map(McpServer::immediate)
                        .toList())
                .build();
    }

    /** Queues a tool's calls on the given single-threaded scheduler. A cancelled call gets no answer. */
    private static McpServerFeatures.AsyncToolSpecification runOn(
            Scheduler scheduler, ToolCalls calls, McpServerFeatures.SyncToolSpecification spec) {
        return new McpServerFeatures.AsyncToolSpecification(
                spec.tool(),
                (exchange, request) -> Mono.fromCallable(() -> {
                            IndexRun run = new IndexRun(progress(exchange, request));
                            calls.find(request.meta()).start(run);
                            if (run.isCancelled()) return null;
                            McpSchema.CallToolResult result = ScopedValue.where(CURRENT_RUN, run)
                                    .call(() -> spec.callHandler().apply(new McpSyncServerExchange(exchange), request));
                            return run.isCancelled() ? null : result;
                        })
                        .doFinally(_ -> calls.finish(request.meta()))
                        .subscribeOn(scheduler));
    }

    /** Sends progress if the client asked for it. Losing such a message must not disturb the call. */
    private static IndexRun.Listener progress(McpAsyncServerExchange exchange, McpSchema.CallToolRequest request) {
        Object token = request.meta() == null ? null : request.meta().get("progressToken");
        if (token == null) return (_, _, _) -> {};
        return (done, total, message) -> exchange.progressNotification(
                        new McpSchema.ProgressNotification(token, done, total, message))
                .subscribe(_ -> {}, failure -> LOG.debug("Progress was not sent", failure));
    }

    /** Serves a prompt directly; prompts only fill in a template. */
    private static McpServerFeatures.AsyncPromptSpecification immediate(
            McpServerFeatures.SyncPromptSpecification spec) {
        return new McpServerFeatures.AsyncPromptSpecification(
                spec.prompt(),
                (exchange, request) -> Mono.fromCallable(
                        () -> spec.promptHandler().apply(new McpSyncServerExchange(exchange), request)));
    }

    // ── tool registration ─────────────────────────────────────────────────────

    /**
     * Builds the complete MCP tool registry with input schemas, negotiated output schemas, and handlers.
     *
     * @return tool specifications in the order advertised to MCP clients
     */
    public List<McpServerFeatures.SyncToolSpecification> buildToolSpecifications() {
        List<McpServerFeatures.SyncToolSpecification> specs = new ArrayList<>();

        specs.add(specification(
                "index_workspace",
                "Index Workspace",
                "Analyze one or more Java or Kotlin/JVM project roots and build the internal architecture model.",
                schema().reqArray("paths", TYPE_STRING, "Project root directory paths to analyze")
                        .optArray(
                                "classpath",
                                TYPE_STRING,
                                "Absolute paths of JARs or class directories to resolve Kotlin types against")
                        .opt(
                                "force",
                                TYPE_BOOLEAN,
                                "Index even if nothing has changed since the last complete result (default false)"),
                schema().opt(WORKSPACE_ID, TYPE_STRING, "Id of the indexed workspace; pass it to query tools")
                        .opt("appCount", TYPE_INTEGER, "Indexed application count")
                        .opt("componentCount", TYPE_INTEGER, "Indexed component count")
                        .opt("entrypointCount", TYPE_INTEGER, "Indexed entrypoint count")
                        .opt(
                                "status",
                                TYPE_STRING,
                                "complete | partial | failed — partial means that some source file has a problem")
                        .opt(
                                "reused",
                                TYPE_BOOLEAN,
                                "True if nothing has changed, so that the last result is still used")
                        .opt(SNAPSHOT_ID, TYPE_STRING, "Id of the resulting snapshot; absent if the run failed")
                        .opt("activeSnapshotId", TYPE_STRING, "Snapshot that queries use by default")
                        .opt("activeStatus", TYPE_STRING, "complete | partial")
                        .opt(
                                "activePredatesRequest",
                                TYPE_BOOLEAN,
                                "True if queries keep using an earlier complete snapshot because this one is partial")
                        .opt("startedAt", TYPE_STRING, "Start of the run")
                        .opt("durationMillis", TYPE_INTEGER, "Duration of the run")
                        .opt("stageMillis", "object", "Duration by stage, including storing the graph")
                        .opt("versions", "object", "Versions of the server and the analyses that ran")
                        .opt("classpathEntries", TYPE_INTEGER, "Number of supplied libraries")
                        .optArraySchema("coverage", coverageItemSchema()),
                args -> indexTool.execute(args, CURRENT_RUN.isBound() ? CURRENT_RUN.get() : new IndexRun())));

        specs.add(toolSpec(
                "get_index_diagnostics",
                "Get Index Diagnostics",
                "Report how complete the indexed graph is: status, files covered per module and language, versions, timings, problems, and known limitations.",
                schema().opt("module", TYPE_STRING, "Only this module (exact name)")
                        .opt(LANGUAGE, TYPE_STRING, "java | kotlin")
                        .opt("severity", TYPE_STRING, "error | warning | info")
                        .opt(
                                "category",
                                TYPE_STRING,
                                "syntax | source-failure | frontend-failure | identity-collision | excluded-module | deployment-file | language-version")
                        .opt("limit", TYPE_INTEGER, "Maximum diagnostics returned (default 200, at most 5000)"),
                schema().opt(SNAPSHOT_ID, TYPE_STRING, "Snapshot the report describes")
                        .opt("status", TYPE_STRING, "complete | partial")
                        .opt("startedAt", TYPE_STRING, "Start of the run")
                        .opt("durationMillis", TYPE_INTEGER, "Duration of the run until the graph was stored")
                        .opt("stageMillis", "object", "Duration by stage")
                        .opt("versions", "object", "Versions of the server and the analyses that ran")
                        .opt("classpathEntries", TYPE_INTEGER, "Number of supplied libraries")
                        .opt("snapshots", "array", "Retained snapshots with id and status; the first is the default")
                        .optArraySchema("coverage", coverageItemSchema())
                        .opt("diagnostics", "array", "Problems and notes matching the filters")
                        .opt("diagnosticCount", TYPE_INTEGER, "Number of matches before the limit")
                        .optArray("limitations", TYPE_STRING, "What the analysis does not do for these sources"),
                diagnosticsTool::execute));

        specs.add(toolSpec(
                "list_apps",
                "List Applications",
                "List recognized applications, modules, and their packaging types.",
                schema(),
                schema().opt("apps", "array", "Indexed application nodes")
                        .opt("componentCount", TYPE_INTEGER, "Total component count")
                        .opt("entrypointCount", TYPE_INTEGER, "Total entrypoint count")
                        .opt("interfaceCount", TYPE_INTEGER, "Total interface count")
                        .opt("runtimeFlowCount", TYPE_INTEGER, "Total runtime flow count"),
                listAppsTool::execute));

        specs.add(collectionToolSpec(
                "find_entrypoints",
                "Find Entrypoints",
                "Return architecturally relevant entry points: REST endpoints, JMS/messaging consumers, schedulers, EJB methods, CDI event observers, Vert.x EventBus consumers, WebSocket/SSE/gRPC endpoints, and more. All filters are combinable.",
                schema().opt(APP_ID, TYPE_STRING, APP_ID_DESCRIPTION)
                        .opt(
                                "type",
                                TYPE_STRING,
                                "REST_ENDPOINT | JMS_CONSUMER | MESSAGING_CONSUMER | MESSAGING_PRODUCER | CDI_EVENT_OBSERVER | SCHEDULER | EJB_BUSINESS_METHOD | RMI_ENDPOINT | MAIN_METHOD | STREAM_COLLECTOR | UI_ROOT | UI_EVENT | EVENT_BUS_CONSUMER | WEBSOCKET_ENDPOINT | SSE_ENDPOINT | GRPC_METHOD | UNKNOWN")
                        .opt(
                                "httpMethod",
                                TYPE_STRING,
                                "Filter REST endpoints by HTTP verb: GET | POST | PUT | DELETE | PATCH | HEAD | OPTIONS")
                        .opt(
                                "path",
                                TYPE_STRING,
                                "Filter by path prefix — returns all endpoints at or below this path (e.g. '/customer' returns /customer, /customer/{id}, /customer/{id}/address/{aid}, ...)")
                        .opt(LANGUAGE, TYPE_STRING, "java | kotlin — language of the declaring component"),
                "entrypoints",
                nodeItemSchema(),
                entrypointsTool::execute));

        specs.add(collectionToolSpec(
                "find_components",
                "Find Components",
                "Return architecture-relevant components (services, repositories, EJBs, entities, etc.).",
                schema().opt(APP_ID, TYPE_STRING, APP_ID_DESCRIPTION)
                        .opt(
                                "type",
                                TYPE_STRING,
                                "REST_RESOURCE | SERVICE | REPOSITORY | ENTITY | EJB_STATELESS | EJB_STATEFUL | EJB_SINGLETON | MESSAGE_DRIVEN_BEAN | SCHEDULER | HTTP_CLIENT | CDI_EVENT_CONSUMER | CDI_EVENT_PRODUCER | REMOTE_SERVICE | UTILITY | UNKNOWN")
                        .opt("technology", TYPE_STRING, "quarkus | javaee | jpa")
                        .opt(LANGUAGE, TYPE_STRING, "java | kotlin"),
                "components",
                nodeItemSchema(),
                componentsTool::execute));

        specs.add(collectionToolSpec(
                "get_component_dependencies",
                "Get Component Dependencies",
                "Return relevant dependencies for a component, with optional depth limit and condensation of non-architectural intermediaries.",
                schema().opt(
                                "componentId",
                                TYPE_STRING,
                                "Component ID — the fully-qualified class name, e.g. com.example.UserService")
                        .opt("name", TYPE_STRING, "Component simple name (partial match)")
                        .opt("depth", TYPE_INTEGER, "Traversal depth (default 1, max 5)")
                        .opt("condensed", "boolean", "Remove UTILITY/UNKNOWN intermediaries (default true)")
                        .opt(
                                "includeExternal",
                                "boolean",
                                "Also list types of supplied libraries that the components use (default true)"),
                "dependencies",
                edgeItemSchema(),
                dependenciesTool::execute));

        specs.add(collectionToolSpec(
                "infer_containers",
                "Infer Containers",
                "Group components into logical containers (api / service / repository / domain / messaging / scheduling).",
                schema().opt(APP_ID, TYPE_STRING, APP_ID_DESCRIPTION),
                "containers",
                nodeItemSchema(),
                containersTool::execute));

        specs.add(toolSpec(
                "render_mermaid_flowchart",
                "Render Mermaid Flowchart",
                "Render a Mermaid flowchart for static architecture views (system / container / component level).",
                schema().opt(APP_ID, TYPE_STRING, APP_ID_DESCRIPTION)
                        .opt(
                                "level",
                                TYPE_STRING,
                                "system | container | module | component (default: component) — module shows WAR deployment-unit with embedded JAR internal_modules"),
                diagramOutput(),
                flowchartTool::execute));

        specs.add(toolSpec(
                "call_flow",
                "Call Flow",
                "Return the runtime call flow for an entry point: ordered steps and a Mermaid sequence diagram. Participants carry their architectural role; messages show the calls in order, with async and messaging hops dashed.",
                schema().opt(ENTRYPOINT_ID, TYPE_STRING, "Entrypoint ID (from find_entrypoints)")
                        .opt(
                                ENTRYPOINT_NAME,
                                TYPE_STRING,
                                "Entrypoint path, name, or 'METHOD /path' (e.g. 'GET /account') for HTTP-method disambiguation"),
                schema().opt("steps", "array", "Ordered call-flow steps")
                        .opt("diagram", TYPE_STRING, "Rendered Mermaid sequence diagram"),
                callFlowTool::execute));

        specs.add(toolSpec(
                "render_source_overview",
                "Render Source Overview",
                "Render a package-aware Mermaid source overview with components and dependency edges.",
                schema().opt(
                                "maxComponentsPerPackage",
                                TYPE_INTEGER,
                                "Maximum rendered component nodes per package (default 25)"),
                diagramOutput(),
                sourceOverviewTool::execute));

        specs.add(toolSpec(
                "render_dependency_map",
                "Render Dependency Map",
                "Render an aggregated Mermaid dependency map grouped by source responsibility.",
                schema(),
                diagramOutput(),
                dependencyMapTool::execute));

        specs.add(toolSpec(
                "render_component_dependency_diagram",
                "Render Component Dependency Diagram",
                "Render a focused Mermaid dependency diagram for one component.",
                schema().opt("componentId", TYPE_STRING, "Component ID")
                        .opt("name", TYPE_STRING, "Component simple name or partial qualified name")
                        .opt("depth", TYPE_INTEGER, "Traversal depth (default 2)")
                        .opt(
                                "includeExternalTypes",
                                "boolean",
                                "Show types of supplied libraries that the components use (default false)"),
                diagramOutput(),
                dependencyDiagramTool::execute));

        specs.add(toolSpec(
                "export_architecture_docs",
                "Export Architecture Docs",
                "Write Markdown architecture documentation with MCP-generated Mermaid diagrams.",
                schema().opt("outputPath", TYPE_STRING, "Output Markdown path (default docs/GENERATED_ARCHITECTURE.md)")
                        .opt(
                                FOCUS_COMPONENT,
                                TYPE_STRING,
                                "Component used for the dependency slice (default McpServer)"),
                schema().opt("outputPath", TYPE_STRING, "Written file path"),
                exportDocsTool::execute));

        specs.add(toolSpec(
                "export_graph_architecture_poc",
                "Export Graph Architecture POC",
                "Write a graph-centric architecture POC document with graph metadata, property examples, and MCP query samples.",
                schema().opt(
                                "outputPath",
                                TYPE_STRING,
                                "Output Markdown path (default docs/SOURCE_ARCHITECTURE_POC.md)")
                        .opt(
                                FOCUS_COMPONENT,
                                TYPE_STRING,
                                "Component used for the graph focus slice (default McpServer)"),
                schema().opt("outputPath", TYPE_STRING, "Written file path"),
                exportGraphPocTool::execute));

        specs.add(toolSpec(
                "export_graph_data",
                "Export Graph Data",
                "Write architecture graph JSON for standalone visual graph viewers, including raw snapshot data and viewer-ready projections.",
                schema().opt("outputPath", TYPE_STRING, "Output JSON path (default docs/GRAPH_DATA.json)")
                        .opt(
                                "limit",
                                TYPE_INTEGER,
                                "Maximum graph nodes to export, at most 50000. By default everything but the single steps of data flows is always exported, and those up to 5000 nodes"),
                schema().opt("outputPath", TYPE_STRING, "Written file path")
                        .opt("nodeCount", TYPE_INTEGER, "Exported node count")
                        .opt("edgeCount", TYPE_INTEGER, "Exported edge count")
                        .opt("omittedNodeCount", TYPE_INTEGER, "Nodes left out because of the limit"),
                exportGraphDataTool::execute));

        specs.add(toolSpec(
                "export_graph_viewer",
                "Export Graph Viewer",
                "Write a single-file HTML viewer using the same graph export payload as export_graph_data. It works offline.",
                schema().opt("outputPath", TYPE_STRING, "Output HTML path (default docs/GRAPH_VIEWER.html)")
                        .opt(
                                "limit",
                                TYPE_INTEGER,
                                "Maximum graph nodes to export, at most 50000. By default everything but the single steps of data flows is always exported, and those up to 5000 nodes"),
                schema().opt("outputPath", TYPE_STRING, "Written file path")
                        .opt("nodeCount", TYPE_INTEGER, "Exported node count")
                        .opt("edgeCount", TYPE_INTEGER, "Exported edge count")
                        .opt("omittedNodeCount", TYPE_INTEGER, "Nodes left out because of the limit"),
                exportGraphViewerTool::execute));

        specs.add(graphToolSpec(
                "query_architecture_graph",
                "Query Architecture Graph",
                "Query the architecture as a graph: summary, node search, neighborhoods, paths, or impact slices.",
                schema().opt(
                                "action",
                                TYPE_STRING,
                                "summary | find_nodes | find_edges | neighborhood | paths | impacted_by")
                        .opt(
                                "label",
                                TYPE_STRING,
                                "Node label for find_nodes: Application | Component | Entrypoint | Interface | Container | Deployment | ExternalSystem | ExternalType | PersistenceUnit | DataSource | PersistenceOperation | TransactionBoundary | RuntimeFlow | RuntimeFlowStep | DataFlowPath | DataFlowSink | PipelineChain")
                        .opt("query", TYPE_STRING, "Free-text node search")
                        .opt(
                                "filters",
                                "object",
                                "Property filters, with numeric comparisons such as {\"confidence\":\"<=0.6\"}")
                        .opt("nodeId", TYPE_STRING, "Node ID for neighborhood or impacted_by")
                        .opt("fromId", TYPE_STRING, "Source node ID for paths")
                        .opt("toId", TYPE_STRING, "Target node ID for paths")
                        .opt("direction", TYPE_STRING, "in | out | both for neighborhood")
                        .opt(MAX_DEPTH, TYPE_INTEGER, "Traversal depth for paths or impacted_by")
                        .opt(
                                "includeInferred",
                                TYPE_BOOLEAN,
                                "Whether paths and impacted_by also follow relationships whose resolution is inferred, ambiguous or unresolved. Default: false")
                        .opt(
                                "limit",
                                TYPE_INTEGER,
                                "Maximum returned rows, at most 50000. find_nodes is unlimited by default; other actions default to 256 and set truncated when they cut")
                        .opt("type", TYPE_STRING, "Shorthand filter: node or edge type property")
                        .opt("technology", TYPE_STRING, "Shorthand filter: technology property (e.g. quarkus, jpa)")
                        .opt(LANGUAGE, TYPE_STRING, "Shorthand filter: java | kotlin — components only")
                        .opt("module", TYPE_STRING, "Shorthand filter: module/app ID property")
                        .opt("packageName", TYPE_STRING, "Shorthand filter: packageName property (partial match)")
                        .opt(
                                "entrypointReachable",
                                TYPE_STRING,
                                "Shorthand filter: true | false — only nodes reachable from an entrypoint")
                        .opt(
                                "workflowRelevant",
                                TYPE_STRING,
                                "Shorthand filter: true | false — only workflow-relevant components")
                        .opt(
                                "businessRelevant",
                                TYPE_STRING,
                                "Shorthand filter: true | false — only business-relevant components")
                        .opt(
                                "infrastructureRole",
                                TYPE_STRING,
                                "Shorthand filter: component role such as scheduler, repository, utility")
                        .opt(
                                "primaryRole",
                                TYPE_STRING,
                                "Shorthand filter: entrypoint | business-service | data-access | domain-model | integration | support")
                        .opt(
                                "supportRole",
                                TYPE_STRING,
                                "Shorthand filter: configuration, mapper, converter, redis-lock, migration-initializer, security-configuration, utility, etc.")
                        .opt(
                                "agentCategory",
                                TYPE_STRING,
                                "Shorthand filter: core-workflow | boundary | data | integration | supporting-infrastructure | low-signal")
                        .opt(
                                "classificationEvidence",
                                TYPE_STRING,
                                "Shorthand filter: source evidence fragment such as package:redis or stereotype:configuration")
                        .opt("isCrossModule", TYPE_STRING, "Shorthand filter: true | false — only cross-module edges")
                        .opt(
                                "isRuntimeRelevant",
                                TYPE_STRING,
                                "Shorthand filter: true | false — only runtime-relevant edges")
                        .opt("isCondensable", TYPE_STRING, "Shorthand filter: true | false — only condensable edges")));

        specs.add(toolSpec(
                "answer_architecture_question",
                "Answer Architecture Question",
                "Answer a stable maintenance-question family directly from graph evidence, retaining unresolved and ambiguous facts. "
                        + "Accepts either a typed 'family' selector or a natural-language 'question'.",
                schema().opt(
                                "family",
                                TYPE_STRING,
                                "persistence_destination | consumer_context | impact | transaction_context | "
                                        + "endpoint_context | messaging_flow | state_lifecycle | scheduled_workflow | "
                                        + "external_integration_context | configuration_context | relationship")
                        .opt(
                                "question",
                                TYPE_STRING,
                                "Natural-language question. Used to infer 'family' and subject when 'family' is omitted; "
                                        + "an explicit 'family' always takes precedence.")
                        .opt("entrypoint", TYPE_STRING, "Entrypoint ID, name, or METHOD /path")
                        .opt("component", TYPE_STRING, "Component simple name or qualified ID")
                        .opt("query", TYPE_STRING, "Persistence operation/entity or component query")
                        .opt("param", TYPE_STRING, "Tracked entrypoint parameter for persistence questions")
                        .opt("method", TYPE_STRING, "Method name for component transaction questions")
                        .opt("field", TYPE_STRING, "Shared-state field name for state_lifecycle questions")
                        .opt("target", TYPE_STRING, "Second subject for relationship path questions")
                        .opt(MAX_DEPTH, TYPE_INTEGER, "Maximum impact/reverse-endpoint traversal depth (default 4)"),
                schema().opt("family", TYPE_STRING, "Resolved question family, or 'unsupported'/'needs-clarification'")
                        .opt(
                                "status",
                                TYPE_STRING,
                                "resolved | partial | ambiguous | needs-clarification | unsupported")
                        .opt("request", "object", "Canonical semantic selectors used for durable concept identity")
                        .opt(
                                "interpretation",
                                "object",
                                "Natural-language interpretation: intent, confidence, subjectCandidates, rawQuestion")
                        .opt("queryPlan", "array", "Ordered graph operations performed to produce this answer")
                        .opt("subject", "object", "Resolved subject with normalized evidence")
                        .opt("answer", "object", "Family-specific stable answer contract")
                        .opt("evidenceChain", "array", "Nodes and edges supporting this answer's claims")
                        .opt("unresolved", "array", "Explicit unresolved facts")
                        .opt("ambiguous", "array", "Explicit ambiguous evidence")
                        .opt("clarifications", "array", "Present only when status is needs-clarification")
                        .opt("suggestedQuestions", "array", "Useful follow-up questions for this subject"),
                architectureQuestionTool::execute));

        specs.add(toolSpec(
                "compile_architecture_question_to_okf",
                "Compile Architecture Question to OKF",
                "Explicitly compile a reviewed answer_architecture_question structured result into one project-local OKF investigation concept.",
                schema().req("result", "object", "Exact structuredContent returned by answer_architecture_question")
                        .opt(
                                "projectPath",
                                TYPE_STRING,
                                "Indexed project root; required when multiple roots are indexed")
                        .opt("bundlePath", TYPE_STRING, "Project-relative OKF bundle path (default docs/agent-wiki)")
                        .opt("templatePath", TYPE_STRING, "Optional project-relative custom Markdown template")
                        .opt(
                                "allowOverwrite",
                                TYPE_BOOLEAN,
                                "Replace an existing ArchLens-generated concept (default false)"),
                schema().opt("status", TYPE_STRING, "created | updated | overwrite-required")
                        .opt("conceptPath", TYPE_STRING, "Written or resolved concept path")
                        .opt("indexPath", TYPE_STRING, "Bundle index path")
                        .opt("logPath", TYPE_STRING, "Bundle log path")
                        .opt("semanticKey", TYPE_STRING, "Full SHA-256 semantic key")
                        .opt("family", TYPE_STRING, "Question family")
                        .opt("answerStatus", TYPE_STRING, "resolved | partial | ambiguous")
                        .opt("warnings", "array", "Overwrite and uncertainty warnings"),
                compileQuestionToOkfTool::execute));

        specs.add(collectionToolSpec(
                "trace_data_flow",
                "Trace Data Flow",
                "Trace how entrypoint parameters flow through the call graph to sinks (persistence, messaging, http-outbound, event-bus, store, file-outbound, object-storage). Requires call-graph data from index_workspace.",
                schema().opt(ENTRYPOINT_ID, TYPE_STRING, "Filter by entrypoint ID (partial match)")
                        .opt(
                                ENTRYPOINT_NAME,
                                TYPE_STRING,
                                "Filter by path, name, or 'METHOD /path' (e.g. 'GET /account') for HTTP-method disambiguation")
                        .opt("param", TYPE_STRING, "Filter by tracked parameter name")
                        .opt(
                                "sinkKind",
                                TYPE_STRING,
                                "Filter by sink kind: persistence | messaging | http-outbound | event-bus | store | file-outbound | object-storage | unknown"),
                "paths",
                Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of(
                                "id", Map.of("type", "string"),
                                "entrypointId", Map.of("type", "string"),
                                "entrypoint", Map.of("type", "string"),
                                "trackedParam", Map.of("type", "string"),
                                "truncated", Map.of("type", "boolean"),
                                "sinks", Map.of("type", "array"))),
                traceDataFlowTool::execute));

        specs.add(toolSpec(
                "render_use_case_timeline",
                "Render Use Case Timeline",
                "Render a Mermaid flowchart of use-case execution: one left-to-right chain per use case, each in its own subgraph, each component hop a node shaped by its role. Execution depth reads as chain length. Useful for comparing depth and component involvement across entry points. Filter to one entry point for a readable chart: unfiltered, it renders only the deepest few use cases and reports the rest via useCasesMatched.",
                schema().opt(ENTRYPOINT_ID, TYPE_STRING, "Filter to a single use case by entrypoint ID")
                        .opt(
                                ENTRYPOINT_NAME,
                                TYPE_STRING,
                                "Filter by path, name, or 'METHOD /path' (e.g. 'GET /account') for HTTP-method disambiguation")
                        .opt(
                                "maxUseCases",
                                TYPE_INTEGER,
                                "Maximum sections to render, deepest first (default 5 unfiltered, 25 when filtered)")
                        .opt(MAX_DEPTH, TYPE_INTEGER, "Maximum steps per section (default 5)"),
                diagramOutput()
                        .opt("useCasesMatched", TYPE_INTEGER, "Use cases matching the filter before truncation")
                        .opt("useCasesShown", TYPE_INTEGER, "Use cases actually rendered as sections")
                        .opt("truncationHint", TYPE_STRING, "Present only when sections were dropped"),
                useCaseTimelineTool::execute));

        specs.add(toolSpec(
                "render_pipeline",
                "Render Pipeline",
                "Render an end-to-end pipeline diagram by stitching data-flow paths across entrypoints via typed workflow links (state handoffs, messaging consumers, event-bus consumers). Produces a single connected Mermaid flowchart per chain rather than separate per-entrypoint diagrams.",
                schema().opt(
                                ENTRYPOINT_NAME,
                                TYPE_STRING,
                                "Filter chains by root entrypoint path, name, or 'METHOD /path' (e.g. 'POST /account') for HTTP-method disambiguation")
                        .opt(
                                "channel",
                                TYPE_STRING,
                                "Filter chains that pass through a messaging link whose channel name contains this substring")
                        .opt(
                                MAX_DEPTH,
                                TYPE_INTEGER,
                                "Maximum pipeline segments to show per chain (default: all; indexing records up to 32)")
                        .opt("maxChains", TYPE_INTEGER, "Maximum number of chains to render (default 5)")
                        .opt(
                                "includeLifecycle",
                                "boolean",
                                "Include CDI lifecycle observer, main-method, and RMI chains (default false)"),
                diagramOutput(),
                pipelineTool::execute));

        specs.add(collectionToolSpec(
                "detect_use_cases",
                "Detect Use Cases",
                "Detect business use cases from indexed entrypoints and their call chains. Uses call-graph data when available; falls back to injection-dependency traversal.",
                schema().opt(
                                "configFile",
                                TYPE_STRING,
                                "Path to a JSON naming config file ({ \"names\": { \"<entrypointId>\": \"Display Name\" } })")
                        .opt("module", TYPE_STRING, "Filter results by app/module ID (partial match)")
                        .opt(MAX_DEPTH, TYPE_INTEGER, "Max call-chain depth shown per use case (default 5)"),
                "useCases",
                Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of(
                                "id", Map.of("type", "string"),
                                "name", Map.of("type", "string"),
                                // Both are null for entrypoints the tool emits as null: a scheduler
                                // or main method has neither an HTTP path nor a channel.
                                "type", Map.of("type", List.of("string", "null")),
                                "channelOrPath", Map.of("type", List.of("string", "null")),
                                "components", Map.of("type", "string"),
                                "methodChain", Map.of("type", "array"))),
                detectUseCasesTool::execute));

        specs.add(toolSpec(
                "render_architecture_view",
                "Render Architecture View",
                "Render a projection-first architecture view from the indexed graph. Start with view=component for C4-style component views. Prioritizes workflow-relevant components over utility fan-in noise.",
                schema().opt("app", TYPE_STRING, APP_NAME_OR_ID)
                        .opt("view", TYPE_STRING, "View kind: component")
                        .opt(
                                MAX_NODES,
                                TYPE_INTEGER,
                                "Maximum component nodes to include (default 500; about 20 stays readable)")
                        .opt(
                                "includeExternalTypes",
                                "boolean",
                                "Show types of supplied libraries that the components use (default false)"),
                diagramOutput(),
                renderArchitectureViewTool::call));

        specs.add(toolSpec(
                "export_likec4_model",
                "Export LikeC4 Model",
                "Export the indexed architecture graph as LikeC4-style model text. Supports workspace (default) or component views for loading into LikeC4 tooling or providing structured LLM context.",
                schema().opt("app", TYPE_STRING, APP_NAME_OR_ID)
                        .opt("view", TYPE_STRING, "View kind: workspace or component (default workspace)")
                        .opt(MAX_NODES, TYPE_INTEGER, "Maximum component nodes to include (default 18)"),
                diagramOutput(),
                exportLikeC4ModelTool::call));

        return specs;
    }

    // ── prompt registration ───────────────────────────────────────────────────

    List<McpServerFeatures.SyncPromptSpecification> buildPromptSpecifications() {
        return List.of(
                promptSpec(
                        "analyze_workspace",
                        "Analyze a Java workspace and summarize the discovered architecture.",
                        List.of(arg("path", "Absolute project or workspace root to index.", true)),
                        """
                        Analyze the Java workspace at `{path}`.

                        Use this workflow:
                        1. Call `index_workspace` with `paths: ["{path}"]`.
                        2. Call `list_apps` to identify modules and packaging.
                        3. Call `find_entrypoints` and `find_components` to map the runtime surface.
                        4. Call `query_architecture_graph` with `action: "summary"` for a concise graph overview.
                        5. Mention uncertainty where component types or technologies are inferred with low confidence.
                        """),
                promptSpec(
                        "generate_architecture_docs",
                        "Generate checked-in architecture documentation for a Java workspace.",
                        List.of(
                                arg("path", "Absolute project or workspace root to index.", true),
                                arg(FOCUS_COMPONENT, "Component name used for focused dependency slices.", false)),
                        """
                        Generate architecture documentation for `{path}`.

                        Use this workflow:
                        1. Call `index_workspace` with `paths: ["{path}"]`.
                        2. Call `export_architecture_docs` with `outputPath: "docs/ARCHITECTURE.md"` and `focusComponent: "{focusComponent}"`.
                        3. Call `export_graph_architecture_poc` with `outputPath: "docs/SOURCE_ARCHITECTURE_POC.md"` and `focusComponent: "{focusComponent}"`.
                        4. Review the tool summaries and report component, dependency, node, and edge counts.
                        """),
                promptSpec(
                        "investigate_component",
                        "Investigate a component's dependencies, graph neighborhood, and impact surface.",
                        List.of(arg("component", "Component simple name, qualified name, or component ID.", true)),
                        """
                        Investigate component `{component}`.

                        Use this workflow:
                        1. Call `find_components` with `query` if available to locate likely component IDs, or use `query_architecture_graph` with `action: "find_nodes"` and `query: "{component}"`.
                        2. Call `get_component_dependencies` with `name: "{component}"`, `depth: 2`, and `condensed: true`.
                        3. Call `render_component_dependency_diagram` with `name: "{component}"` and `depth: 2`.
                        4. Call `query_architecture_graph` with `action: "neighborhood"` for the selected node ID.
                        5. Summarize inbound dependencies, outbound dependencies, runtime-relevant edges, and likely change impact.
                        """),
                promptSpec(
                        "trace_use_case",
                        "Trace an entrypoint or use case through runtime flow, call flow, and data flow.",
                        List.of(arg("entrypoint", "Entrypoint name, path, or entrypoint ID.", true)),
                        """
                        Trace use case `{entrypoint}`.

                        Use this workflow:
                        1. Call `find_entrypoints` to confirm the matching entrypoint.
                        2. Call `call_flow` with `entrypointName: "{entrypoint}"`.
                        3. Call `trace_data_flow` with `entrypointName: "{entrypoint}"`.
                        4. Call `render_use_case_timeline` with `entrypointName: "{entrypoint}"`.
                        5. Explain the request path, component hops, data sinks, and any missing call-graph evidence.
                        """),
                promptSpec(
                        "architecture_view",
                        "Generate a projection-first architecture view from the indexed graph.",
                        List.of(
                                arg("app", APP_NAME_OR_ID, true),
                                arg("view", "View kind: component", false),
                                arg(MAX_NODES, "Maximum nodes", false)),
                        """
                        1. If no workspace has been indexed yet, call `index_workspace` first.
                        2. Call `render_architecture_view` with `app: "{app}"`, `view: "{view}"`, and `maxNodes: {maxNodes}` (about 20 stays readable).
                        3. If the output contains a %% Warnings section, report it to the user and suggest increasing maxNodes or re-indexing.
                        4. If the user asks for LikeC4, call `export_likec4_model` with the same arguments.
                        5. Explain that the output is a projection of source-derived graph facts — do not invent actors, components, or edges.
                        """),
                promptSpec(
                        "find_pipeline",
                        "Find cross-entrypoint or messaging/store-linked pipeline chains.",
                        List.of(arg(
                                "filter", "Optional entrypoint name, HTTP path, or messaging channel filter.", false)),
                        """
                        Find pipeline chains matching `{filter}`.

                        Use this workflow:
                        1. Call `trace_data_flow` to inspect available data-flow paths and sinks.
                        2. Call `render_pipeline` with `entrypointName: "{filter}"`, `channel: "{filter}"`, `maxDepth: 8`, and `maxChains: 5`.
                        3. If no chains match, call `query_architecture_graph` with `action: "find_edges"`, `label: "WORKFLOW_LINK"`, and filters such as `kind: "STATE_HANDOFF"` or `kind: "MESSAGING"` where useful.
                        4. Summarize each pipeline segment, bridge kind, channel/store name, and downstream consumer.
                        """),
                promptSpec(
                        "answer_maintenance_question",
                        "Answer one of ArchLens' stable maintenance-question families with explicit uncertainty.",
                        List.of(
                                arg(
                                        "family",
                                        "persistence_destination, consumer_context, impact, or transaction_context.",
                                        true),
                                arg(
                                        "subject",
                                        "Entrypoint, component, method, parameter, or entity to investigate.",
                                        true)),
                        """
                        Answer the `{family}` question for `{subject}`.

                        Use this workflow:
                        1. Call `answer_architecture_question` with `family: "{family}"` and the matching `entrypoint`, `component`, `method`, `param`, or `query` selector — or omit `family` and pass a natural-language `question` instead; an explicit `family` always wins if both are given.
                        2. Treat `status=partial` or `status=ambiguous` as part of the answer, not as a failed query.
                        3. Report the returned evidence chain, unresolved facts, and ambiguity without inventing missing runtime configuration.
                        4. Use `query_architecture_graph` only for an optional deeper drill-down.
                        """),
                promptSpec(
                        "compile_architecture_question_knowledge",
                        "Build durable architecture knowledge from a reviewed architecture question.",
                        List.of(
                                arg("question", "Natural-language architecture question to answer and compile.", true),
                                arg("projectPath", "Indexed project root for the OKF bundle.", true),
                                arg("bundlePath", "Project-relative OKF bundle path.", false)),
                        """
                        Build durable architecture knowledge for `{question}` in `{projectPath}`.

                        1. Call `answer_architecture_question` with `question: "{question}"`.
                        2. Review its structuredContent. Do not compile status `unsupported` or `needs-clarification`.
                        3. Treat `partial` and `ambiguous` as compilable knowledge and preserve their warnings.
                        4. Only after review, call `compile_architecture_question_to_okf` with the exact structuredContent as `result`, `projectPath: "{projectPath}"`, and `bundlePath: "{bundlePath}"` (default `docs/agent-wiki`).
                        5. If the compiler returns `overwrite-required`, report the target and ask for explicit authorization before retrying with `allowOverwrite: true`.
                        """));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /**
     * Wires a tool handler into the SDK's spec type. Every response carries the handler's text
     * unchanged in {@code content[0].text}, plus (when non-null) the handler's structured payload
     * in {@code structuredContent}, matching the declared {@code outputSchema}.
     */
    private McpServerFeatures.SyncToolSpecification toolSpec(
            String name,
            String title,
            String description,
            SchemaBuilder schema,
            SchemaBuilder outputSchema,
            Function<Map<String, Object>, ToolResult> handler) {
        return specification(name, title, description, selectable(schema), outputSchema, inRequestedWorkspace(handler));
    }

    /** Builds a tool specification exactly as declared, without workspace selection. */
    private McpServerFeatures.SyncToolSpecification specification(
            String name,
            String title,
            String description,
            SchemaBuilder schema,
            SchemaBuilder outputSchema,
            Function<Map<String, Object>, ToolResult> handler) {

        McpSchema.Tool tool = McpSchema.Tool.builder(name, schema.build())
                .title(title)
                .description(description)
                .outputSchema(outputSchema.build())
                .build();

        return new McpServerFeatures.SyncToolSpecification(tool, (exchange, request) -> {
            Map<String, Object> args;
            if (request.arguments() != null) {
                args = request.arguments();
            } else {
                args = Map.of();
            }
            ToolResult result = handler.apply(args);
            McpSchema.CallToolResult.Builder resultBuilder = McpSchema.CallToolResult.builder()
                    .addTextContent(result.text())
                    .structuredContent(result.structured() == null ? Map.of() : result.structured())
                    .isError(result.error());
            return resultBuilder.build();
        });
    }

    /** Wraps collection output in a named object, as MCP 2025-11-25 requires an object root. */
    private McpServerFeatures.SyncToolSpecification collectionToolSpec(
            String name,
            String title,
            String description,
            SchemaBuilder inputSchema,
            String collectionKey,
            Map<String, Object> itemSchema,
            Function<Map<String, Object>, ToolResult> handler) {
        SchemaBuilder outputSchema = schema().reqArraySchema(collectionKey, itemSchema);
        // Selection sits inside the wrapper, so its error gets the collection's shape too.
        Function<Map<String, Object>, ToolResult> scoped = inRequestedWorkspace(handler);
        return specification(name, title, description, selectable(inputSchema), outputSchema, args -> {
            ToolResult result = scoped.apply(args);
            Object structured = result.structured() == null ? List.of() : result.structured();
            return new ToolResult(result.text(), Map.of(collectionKey, structured), result.error());
        });
    }

    /** Declares the optional selectors every query tool accepts. */
    private static SchemaBuilder selectable(SchemaBuilder inputSchema) {
        return inputSchema
                .opt(
                        WORKSPACE_ID,
                        TYPE_STRING,
                        "Workspace to query, as returned by index_workspace (default: the last one indexed)")
                .opt(
                        SNAPSHOT_ID,
                        TYPE_STRING,
                        "Snapshot of that workspace to query, as returned by index_workspace (default: the latest complete one, or else the latest partial one)");
    }

    /**
     * Runs a handler against the workspace and snapshot its arguments select. The selectors are removed
     * first, so they cannot end up in results that echo or hash their request.
     */
    private Function<Map<String, Object>, ToolResult> inRequestedWorkspace(
            Function<Map<String, Object>, ToolResult> handler) {
        return args -> {
            String workspace = Objects.toString(args.get(WORKSPACE_ID), null);
            String snapshot = Objects.toString(args.get(SNAPSHOT_ID), null);
            Map<String, Object> remaining = new LinkedHashMap<>(args);
            remaining.remove(WORKSPACE_ID);
            remaining.remove(SNAPSHOT_ID);
            try {
                Optional<ToolResult> result = cache.inWorkspace(workspace, snapshot, () -> handler.apply(remaining));
                return result.isPresent() ? result.get() : unknownSelection(workspace, snapshot);
            } catch (IOException error) {
                return ToolResult.error("Error loading workspace: " + error.getMessage());
            }
        };
    }

    /** Explains which part of a selection does not exist. */
    private ToolResult unknownSelection(String workspace, String snapshot) throws IOException {
        List<ModelCache.Snapshot> known = cache.snapshots(workspace);
        if (snapshot == null || known.isEmpty()) {
            return ToolResult.error(
                    workspace == null
                            ? "No workspace indexed yet. Call index_workspace first."
                            : "Unknown workspaceId '" + workspace
                                    + "'. Call index_workspace and use the workspaceId it returns.");
        }
        return ToolResult.error("Unknown snapshotId '" + snapshot + "'. A newer one may have replaced it. Retained: "
                + known.stream()
                        .map(one -> one.id() + (one.complete() ? " (complete)" : " (partial)"))
                        .collect(Collectors.joining(", "))
                + ".");
    }

    /** Builds the graph-query tool specification with its action-dependent output normalization. */
    private McpServerFeatures.SyncToolSpecification graphToolSpec(
            String name, String title, String description, SchemaBuilder inputSchema) {
        Function<Map<String, Object>, ToolResult> scoped = inRequestedWorkspace(graphTool::execute);
        return specification(
                name,
                title,
                description,
                selectable(inputSchema),
                graphOutputSchema(),
                args -> normalizeGraphResult(args, scoped.apply(args)));
    }

    /** Shapes summary and collection graph results according to action. */
    private ToolResult normalizeGraphResult(Map<String, Object> args, ToolResult result) {
        String action = String.valueOf(args.getOrDefault("action", "summary"));
        if ("summary".equals(action)) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("action", action);
            if (result.structured() instanceof Map<?, ?> values) {
                for (Map.Entry<?, ?> entry : values.entrySet()) {
                    summary.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return new ToolResult(result.text(), summary, result.error());
        }

        String collectionKey = graphCollectionKey(action);
        if (collectionKey == null) {
            return new ToolResult(result.text(), Map.of("action", action), result.error());
        }
        List<?> values = result.structured() instanceof List<?> list ? list : List.of();
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("action", action);
        structured.put(collectionKey, values);
        if (result.truncated()) structured.put("truncated", true);
        return new ToolResult(result.text(), structured, result.error(), result.truncated());
    }

    /** Maps graph actions to their stable response collection property. */
    private static String graphCollectionKey(String action) {
        return switch (action) {
            case "find_nodes", "impacted_by" -> "nodes";
            case "find_edges", "neighborhood" -> "edges";
            case "paths" -> "paths";
            default -> null;
        };
    }

    /** Builds the union schema for graph summaries and action-specific graph collections. */
    private SchemaBuilder graphOutputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("action", Map.of("type", "string"));
        properties.put("nodeCount", Map.of("type", "integer"));
        properties.put("edgeCount", Map.of("type", "integer"));
        properties.put("labels", countMapSchema());
        properties.put("nodes", Map.of("type", "array", "items", nodeItemSchema()));
        properties.put(
                "edges",
                Map.of("oneOf", List.of(countMapSchema(), Map.of("type", "array", "items", edgeItemSchema()))));
        properties.put("paths", Map.of("type", "array", "items", pathItemSchema()));
        properties.put(
                "truncated",
                Map.of("type", "boolean", "description", "Present and true when limit left out part of the result"));
        return schema().raw(Map.of("type", "object", "properties", properties));
    }

    /** Defines a string-keyed object whose values are integer counts. */
    private static Map<String, Object> countMapSchema() {
        return Map.of("type", "object", "additionalProperties", Map.of("type", "integer"));
    }

    /** Defines a graph path item containing ordered node identifiers and edge labels. */
    private static Map<String, Object> pathItemSchema() {
        return Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "nodeIds", Map.of("type", "array", "items", Map.of("type", "string")),
                        "edgeLabels", Map.of("type", "array", "items", Map.of("type", "string"))));
    }

    /** Builds a prompt specification whose handler substitutes request arguments into its template. */
    private McpServerFeatures.SyncPromptSpecification promptSpec(
            String name, String description, List<McpSchema.PromptArgument> args, String template) {
        McpSchema.Prompt prompt = new McpSchema.Prompt(name, description, args);
        return new McpServerFeatures.SyncPromptSpecification(prompt, (exchange, request) -> {
            Map<String, Object> promptArgs;
            if (request.arguments() != null) {
                promptArgs = request.arguments();
            } else {
                promptArgs = Map.of();
            }
            String text = fillTemplate(template, promptArgs);
            return new McpSchema.GetPromptResult(
                    description,
                    List.of(new McpSchema.PromptMessage(McpSchema.Role.USER, new McpSchema.TextContent(text))));
        });
    }

    /** Creates one MCP prompt argument declaration. */
    private static McpSchema.PromptArgument arg(String name, String description, boolean required) {
        return new McpSchema.PromptArgument(name, description, required);
    }

    static String fillTemplate(String template, Map<String, Object> args) {
        String result = template.strip();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String value;
            if (entry.getValue() == null) {
                value = "";
            } else {
                value = entry.getValue().toString();
            }
            result = result.replace("{" + entry.getKey() + "}", value);
        }
        return result.replaceAll("\\{[A-Za-z0-9_]+}", "");
    }

    /** Starts an object-oriented JSON Schema builder. */
    private static SchemaBuilder schema() {
        return new SchemaBuilder();
    }

    /** Minimal output schema for diagram-rendering tools whose real payload is the text content, not structured data. */
    private static SchemaBuilder diagramOutput() {
        return new SchemaBuilder().opt("diagramType", TYPE_STRING, "Rendered diagram format, e.g. mermaid or likec4");
    }

    /** Reusable item shape for tools returning {@code GraphQuery.GraphNode}s: id, name, label, and a free-form properties bag. */
    private static Map<String, Object> nodeItemSchema() {
        return Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "id", Map.of("type", "string"),
                        "name", Map.of("type", "string"),
                        "label", Map.of("type", "string"),
                        "properties", Map.of("type", "object"),
                        "evidence", evidenceSchema()));
    }

    /** Shape of what one language's files in one module contributed. */
    private static Map<String, Object> coverageItemSchema() {
        return Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "module", Map.of("type", "string"),
                        "language", Map.of("type", "string"),
                        "languageVersion", Map.of("type", "string"),
                        "discoveredFiles", Map.of("type", "integer"),
                        "parsedFiles", Map.of("type", "integer"),
                        "failedFiles", Map.of("type", "integer"),
                        "references", countMapSchema()));
    }

    /** Reusable item shape for tools returning {@code GraphQuery.GraphEdge}s. */
    private static Map<String, Object> edgeItemSchema() {
        return Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "fromId", Map.of("type", "string"),
                        "toId", Map.of("type", "string"),
                        "label", Map.of("type", "string"),
                        "properties", Map.of("type", "object"),
                        "evidence", evidenceSchema()));
    }

    /** Defines the common source and confidence evidence object embedded in graph items. */
    private static Map<String, Object> evidenceSchema() {
        return Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "derivedFrom", Map.of("type", "string"),
                        "sourceFile", Map.of("type", "string"),
                        "sourceLine", Map.of("type", "integer"),
                        "confidence", Map.of("type", "number"),
                        "confidenceBand", Map.of("type", "string"),
                        "ambiguous", Map.of("type", "boolean"),
                        "evidence", Map.of("type", "string")));
    }

    /** Builds the small subset of JSON Schema used by MCP tool inputs and structured outputs. */
    private static final class SchemaBuilder {
        /** Object properties accumulated in declaration order. */
        private final Map<String, Object> props = new LinkedHashMap<>();

        /** Property names that must be present in an object instance. */
        private final List<String> required = new ArrayList<>();

        private Map<String, Object> rawSchema;

        SchemaBuilder opt(String name, String type, String description) {
            props.put(name, Map.of("type", type, "description", description));
            return this;
        }

        SchemaBuilder req(String name, String type, String description) {
            props.put(name, Map.of("type", type, "description", description));
            required.add(name);
            return this;
        }

        SchemaBuilder reqArray(String name, String itemType, String description) {
            props.put(name, Map.of("type", "array", "items", Map.of("type", itemType), "description", description));
            required.add(name);
            return this;
        }

        SchemaBuilder optArray(String name, String itemType, String description) {
            props.put(name, Map.of("type", "array", "items", Map.of("type", itemType), "description", description));
            return this;
        }

        SchemaBuilder reqArraySchema(String name, Map<String, Object> itemSchema) {
            props.put(name, Map.of("type", "array", "items", itemSchema));
            required.add(name);
            return this;
        }

        SchemaBuilder optArraySchema(String name, Map<String, Object> itemSchema) {
            props.put(name, Map.of("type", "array", "items", itemSchema));
            return this;
        }

        SchemaBuilder raw(Map<String, Object> value) {
            this.rawSchema = new LinkedHashMap<>(value instanceof SequencedMap<?, ?> ? value : new TreeMap<>(value));
            return this;
        }

        /**
         * Builds the schema with a key order that is the same in every JVM, so clients can cache
         * {@code tools/list} and the prompts built from it.
         */
        Map<String, Object> build() {
            Map<String, Object> stable = new LinkedHashMap<>();
            assemble().forEach((key, value) -> stable.put(key, withStableOrder(value)));
            return stable;
        }

        /**
         * Copies a schema value, keeping the order of sequenced maps (declared properties) and
         * sorting the others, because {@code Map.of} iterates differently in each JVM.
         */
        private static Object withStableOrder(Object value) {
            if (value instanceof List<?> list) {
                return list.stream().map(SchemaBuilder::withStableOrder).toList();
            }
            if (!(value instanceof Map<?, ?> map)) {
                return value;
            }
            Map<?, ?> ordered = map instanceof SequencedMap<?, ?> ? map : new TreeMap<>(map);
            Map<String, Object> copy = new LinkedHashMap<>();
            ordered.forEach((key, nested) -> copy.put(String.valueOf(key), withStableOrder(nested)));
            return copy;
        }

        /** Assembles the schema in whichever of the raw or object forms was configured. */
        private Map<String, Object> assemble() {
            if (rawSchema != null) {
                return rawSchema;
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            if (!props.isEmpty()) {
                schema.put("properties", props);
            }
            if (!required.isEmpty()) {
                schema.put("required", required);
            }
            return schema;
        }
    }
}
