package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.*;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import dev.dominikbreu.archlens.workflow.WorkflowTraversalPolicy;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import java.util.*;
import org.apache.commons.lang3.StringUtils;

/**
 * Traces inter-procedural data-flow paths from entrypoint parameters to architectural sinks.
 *
 * <p>A sink is any call edge that reaches a {@link ComponentType#REPOSITORY},
 * {@link ComponentType#HTTP_CLIENT}, or {@link ComponentType#CDI_EVENT_PRODUCER} component,
 * or whose {@link CallEdge#callKind} is {@code messaging} or {@code event-bus}.
 * Writes to shared-state fields recorded in {@link ArchitectureModel#fieldAccesses}
 * are reported as {@code store} sinks so two-phase pipelines (consumer → cache → scheduler)
 * remain visible even though no direct call edge connects them.
 *
 * <p>Parameter propagation uses {@link CallEdge#paramMapping}: when a caller passes a tracked
 * variable by name the callee's parameter name is used for the next hop. When the mapping is
 * absent the original name is carried forward as a best-effort approximation.
 *
 * <p>For entrypoints with no parameters (e.g. {@link EntrypointType#SCHEDULER}) the tracer
 * additionally seeds tracking from any shared-state field that the entrypoint or its
 * transitively reached methods read. The resulting path's {@code trackedParam} is the
 * field's simple name, so agents can stitch it to the matching {@code store} sink emitted
 * by the consumer phase.
 */
public class DataFlowTracer {

    /** Call-kind and stereotype label used for messaging sinks. */
    private static final String MESSAGING = "messaging";

    /** Evidence of sinks behind an interface whose implementation is not certain. */
    private static final String ASSUMED = "interface-dispatch";

    /** Maximum number of inline call edges followed by one tracked path. */
    private static final int MAX_DEPTH = 8;

    /**
     * Maximum number of functions with exact value flows entered for one entrypoint. The call graph of a
     * user interface has far more routes than anyone could follow.
     */
    private static final int MAX_ENTERED = 5000;

    private static final Set<ComponentType> SINK_TYPES =
            Set.of(ComponentType.REPOSITORY, ComponentType.HTTP_CLIENT, ComponentType.CDI_EVENT_PRODUCER);

    private final WorkflowTraversalPolicy traversalPolicy;

    /** Creates a tracer with default sink classification. */
    public DataFlowTracer() {
        this(new WorkflowTraversalPolicy());
    }

    /**
     * Creates a tracer with the given traversal policy.
     *
     * @param traversalPolicy the policy controlling which call edges are followed
     */
    public DataFlowTracer(WorkflowTraversalPolicy traversalPolicy) {
        this.traversalPolicy = traversalPolicy;
    }

    /** Returns the global OpenTelemetry tracer used to instrument data-flow extraction. */
    private static Tracer tracer() {
        return GlobalOpenTelemetry.getTracer("dev.dominikbreu.archlens");
    }

    /**
     * Traces data-flow paths for all entrypoints in the model.
     *
     * @param model architecture model with call edges and populated entrypoint parameters
     * @return list of data-flow paths; paths with no sinks are omitted
     */
    public List<DataFlowPath> trace(ArchitectureModel model) {
        return trace(model, ModelIndex.build(model));
    }

    /**
     * Traces data-flow paths through the given model using a pre-built index.
     *
     * @param model the architecture model to trace
     * @param index the pre-built model index for efficient lookups
     * @return the list of discovered data-flow paths
     */
    public List<DataFlowPath> trace(ArchitectureModel model, ModelIndex index) {
        Span span = tracer().spanBuilder("dataflow.trace").startSpan();
        try (var _ = span.makeCurrent()) {
            List<DataFlowPath> result = new ArrayList<>();

            for (Entrypoint ep : model.entrypoints) {
                if (!traversalPolicy.isWorkflowRoot(ep)) continue;
                traceEntrypoint(ep, index, result);
            }

            linkStoreSinksToFieldReaders(result, model, index);
            linkMessagingSinksToChannelConsumers(result, model);
            linkPersistenceWritesToReaders(result, model);
            span.setAttribute("paths-found", (long) result.size());
            return result;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    /**
     * For each STORE sink, find every other path whose entrypoint component (or transitively
     * reached methods) reads the same {@code (fieldOwnerComponentId, fieldName)} pair, and
     * record the reader path id on the sink. Lets agents stitch consumer → cache → producer
     * pipelines that span entrypoints.
     */
    private void traceEntrypoint(Entrypoint ep, ModelIndex index, List<DataFlowPath> result) {
        LinkedHashSet<String> trackedNames = collectTrackedNames(ep, index);

        Map<String, DataFlowPath> pathsByOriginal = new LinkedHashMap<>();
        Map<String, String> currentToOriginal = new LinkedHashMap<>();
        for (String tracked : trackedNames) {
            String original = plainName(tracked);
            currentToOriginal.put(tracked, original);
            if (pathsByOriginal.containsKey(original)) continue;
            DataFlowPath path = new DataFlowPath();
            path.id = dev.dominikbreu.archlens.model.ids.DataFlowPathId.of(ep.id, original);
            path.entrypointId = ep.id;
            path.trackedParam = original;
            pathsByOriginal.put(original, path);
        }

        Map<String, Integer> nodeCounters = new LinkedHashMap<>();
        Map<String, String> currentNodeByOriginal = createRootNodes(ep, index, pathsByOriginal, nodeCounters);

        DfsContext ctx = new DfsContext(
                pathsByOriginal, index, new HashSet<>(), nodeCounters, new HashMap<>(), new Assumptions());
        dfs(
                ctx,
                new MethodRef(ep.componentId, ep.name, ep.callable),
                currentToOriginal,
                currentNodeByOriginal,
                0,
                Map.of(),
                null);
        addCallGraphReachMessagingSinks(ep, index, pathsByOriginal);

        for (DataFlowPath path : pathsByOriginal.values()) {
            boolean hasSinks = !path.sinks.isEmpty();
            boolean isConsumer =
                    ep.type == EntrypointType.MESSAGING_CONSUMER || ep.type == EntrypointType.STREAM_COLLECTOR;
            boolean isConsumerWithSteps = isConsumer && !path.steps.isEmpty();
            if (hasSinks || isConsumerWithSteps) result.add(path);
        }
    }

    /**
     * Fallback for messaging sends that are reachable from the entrypoint through the call graph
     * but never entered by the tracked-parameter DFS — e.g. the payload is a freshly constructed
     * local, so no tracked name maps into the wrapper frame. Adds at most one MESSAGING sink per
     * channel not already covered by a data-flow sink, tagged with {@code call-graph-reach}
     * evidence so downstream workflow links carry reduced confidence. Caller-restricted sites use
     * the restriction (the method containing the resolved call site) as the reachability anchor.
     */
    private void addCallGraphReachMessagingSinks(
            Entrypoint ep, ModelIndex index, Map<String, DataFlowPath> pathsByOriginal) {
        if (pathsByOriginal.isEmpty()) return;
        Set<String> coveredChannels = new HashSet<>();
        for (DataFlowPath path : pathsByOriginal.values()) {
            for (DataFlowSink sink : path.sinks) {
                if (sink.kind == DataFlowSink.Kind.MESSAGING && sink.channel != null) {
                    coveredChannels.add(sink.channel);
                }
            }
        }
        Set<MethodRef> reachable = null;
        DataFlowPath firstPath = pathsByOriginal.values().iterator().next();
        for (OutboundSinkSite site : index.outboundSinks.all()) {
            // Where the values are known, a send none of them reaches is unrelated.
            if (site.kind != DataFlowSink.Kind.MESSAGING || site.sources != null) continue;
            String channel = firstNonBlank(site.topic, site.channel);
            if (channel == null || coveredChannels.contains(channel)) continue;
            MethodRef location = site.restrictedCallerComponentId != null
                    ? new MethodRef(
                            site.restrictedCallerComponentId,
                            site.restrictedCallerMethod,
                            site.restrictedCallerCallable)
                    : new MethodRef(site.componentId, site.method, site.callable);
            if (reachable == null) reachable = reachableMethods(ep, index);
            if (!reaches(reachable, location)) continue;
            Component comp = index.components.get(site.componentId);
            DataFlowSink sink = new DataFlowSink(
                    DataFlowSink.Kind.MESSAGING,
                    site.componentId,
                    comp != null ? comp.name : site.componentId.serialize(),
                    site.calleeMethod,
                    site.source);
            sink.channel = channel;
            sink.topic = site.topic;
            sink.broker = site.broker;
            sink.topicPropertyKey = site.topicPropertyKey;
            sink.payloadType = site.payloadType;
            sink.linkEvidence =
                    site.linkEvidence == null ? "call-graph-reach" : site.linkEvidence + "+call-graph-reach";
            sink.calleeQualifiedName = site.calleeQualifiedName;
            sink.callerComponentId = location.component();
            firstPath.sinks.add(sink);
            coveredChannels.add(channel);
        }
    }

    /** Tells whether a reached method can be the given one; either may be known by name only. */
    private static boolean reaches(Set<MethodRef> reachable, MethodRef location) {
        return reachable.contains(location)
                || reachable.stream()
                        .anyMatch(method ->
                                method.byName().equals(location.byName()) && method.mayBe(location.callable()));
    }

    /** Breadth-first closure of inline-traversable call edges from the entrypoint root method. */
    private Set<MethodRef> reachableMethods(Entrypoint ep, ModelIndex index) {
        Set<MethodRef> visited = new HashSet<>();
        java.util.ArrayDeque<MethodRef> queue = new java.util.ArrayDeque<>();
        MethodRef root = new MethodRef(ep.componentId, ep.name, ep.callable);
        visited.add(root);
        queue.add(root);
        while (!queue.isEmpty() && visited.size() < 20_000) {
            MethodRef current = queue.poll();
            for (CallEdge edge : index.callAdj.edges(current)) {
                if (!continues(edge)) continue;
                MethodRef next = new MethodRef(edge.toComponentId, edge.toMethod, edge.toCallable);
                if (visited.add(next)) queue.add(next);
            }
        }
        return visited;
    }

    /** Seeds stable-order tracking from parameters, reachable field reads, and assigned return values. */
    private LinkedHashSet<String> collectTrackedNames(Entrypoint ep, ModelIndex index) {
        LinkedHashSet<String> trackedNames = new LinkedHashSet<>();
        if (ep.parameters.isEmpty()) {
            trackedNames.add("*");
        } else {
            trackedNames.addAll(ep.parameters);
        }
        // A screen shows much state that has nothing to do with what else its code does.
        boolean isUserInterface = ep.type == EntrypointType.UI_ROOT || ep.type == EntrypointType.UI_EVENT;
        if (ep.parameters.isEmpty() && !isUserInterface
                || ep.type == EntrypointType.MESSAGING_PRODUCER
                || ep.type == EntrypointType.SCHEDULER) {
            trackedNames.addAll(collectReachableReadFields(ep, index));
        }
        for (CallEdge e : index.callAdj.edges(new MethodRef(ep.componentId, ep.name, ep.callable))) {
            if (e.returnsTracked && e.assignedToVar != null) {
                trackedNames.add(e.assignedToVar);
            }
        }
        return trackedNames;
    }

    /** Creates one root topology node for each original tracked name. */
    private Map<String, String> createRootNodes(
            Entrypoint ep,
            ModelIndex index,
            Map<String, DataFlowPath> pathsByOriginal,
            Map<String, Integer> nodeCounters) {
        Component comp = index.components.get(ep.componentId);
        String compName = comp != null ? comp.name : ep.componentId.serialize();
        Map<String, String> currentNodeByOriginal = new LinkedHashMap<>();
        for (Map.Entry<String, DataFlowPath> e : pathsByOriginal.entrySet()) {
            String nodeId = nextNodeId(e.getKey(), nodeCounters);
            DataFlowPath path = e.getValue();
            path.flowNodes.add(new DataFlowNode(
                    nodeId, DataFlowNode.Kind.ROOT, ep.componentId, compName, ep.name, e.getKey(), ep.source));
            currentNodeByOriginal.put(e.getKey(), nodeId);
        }
        return currentNodeByOriginal;
    }

    /** Links shared-field store sinks to paths rooted at other entrypoints that transitively read the same field. */
    private void linkStoreSinksToFieldReaders(List<DataFlowPath> paths, ArchitectureModel model, ModelIndex index) {
        // Build entrypointId → set of (fieldOwnerComponentId, fieldName) pairs read transitively.
        Map<dev.dominikbreu.archlens.model.ids.EntrypointId, Set<dev.dominikbreu.archlens.model.ids.FieldRef>>
                readsByEntrypoint = new HashMap<>();
        for (Entrypoint ep : model.entrypoints) {
            if (traversalPolicy.followsState(ep)) {
                readsByEntrypoint.put(ep.id, collectReachableReadFieldKeys(ep, index));
            }
        }

        // Index reader paths by FieldRef → pathIds.
        Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>>
                readerPathsByKey = new HashMap<>();
        for (DataFlowPath p : paths) {
            Set<dev.dominikbreu.archlens.model.ids.FieldRef> keys = readsByEntrypoint.get(p.entrypointId);
            if (keys == null) continue;
            for (dev.dominikbreu.archlens.model.ids.FieldRef key : keys) {
                readerPathsByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
            }
        }

        // Build a one-time index of pathId → entrypointId to guard against same-entrypoint linking.
        // Two paths from the same entrypoint must not be stitched together via a STORE sink —
        // that would create phantom loops back to the same entrypoint in the pipeline diagram.
        Map<dev.dominikbreu.archlens.model.ids.DataFlowPathId, String> pathIdToEpId = new HashMap<>();
        for (DataFlowPath p2 : paths) {
            pathIdToEpId.put(p2.id, p2.entrypointId != null ? p2.entrypointId.serialize() : null);
        }

        for (DataFlowPath p : paths) {
            String pEpIdStr = p.entrypointId != null ? p.entrypointId.serialize() : null;
            for (DataFlowSink s : p.sinks) {
                linkStoreSink(s, p, pEpIdStr, readerPathsByKey, pathIdToEpId);
            }
        }
    }

    /** Adds cross-entrypoint reader path identifiers to one fully identified store sink. */
    private void linkStoreSink(
            DataFlowSink s,
            DataFlowPath p,
            String pEpIdStr,
            Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>>
                    readerPathsByKey,
            Map<dev.dominikbreu.archlens.model.ids.DataFlowPathId, String> pathIdToEpId) {
        if (s.kind != DataFlowSink.Kind.STORE) return;
        if (s.fieldOwnerComponentId == null || s.fieldName == null) return;
        dev.dominikbreu.archlens.model.ids.FieldRef key =
                new dev.dominikbreu.archlens.model.ids.FieldRef(s.fieldOwnerComponentId, s.fieldName);
        List<dev.dominikbreu.archlens.model.ids.DataFlowPathId> readerIds = readerPathsByKey.get(key);
        if (readerIds == null) return;
        for (dev.dominikbreu.archlens.model.ids.DataFlowPathId rid : readerIds) {
            String readerEpId = pathIdToEpId.get(rid);
            if (!rid.equals(p.id)
                    && (readerEpId == null || !readerEpId.equals(pEpIdStr))
                    && !s.linkedPathIds.contains(rid)) {
                s.linkedPathIds.add(rid);
            }
        }
    }

    /**
     * For each MESSAGING sink, find every path whose entrypoint is a consumer on the same
     * broker/destination and record it in {@link DataFlowSink#linkedPathIds}.
     * Matching is normalized by broker and topic so KAFKA:orders.created ≠ RABBITMQ:orders.created.
     */
    private void linkMessagingSinksToChannelConsumers(List<DataFlowPath> paths, ArchitectureModel model) {
        Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByDestination =
                new HashMap<>();
        // Broker-agnostic index: channel name → paths. Used as a fallback when the sink's
        // broker is null (Emitter-field sites where the broker cannot be determined at
        // extraction time, e.g. SmallRye in-memory channels via @Channel-injected Emitter).
        Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByChannel = new HashMap<>();
        Map<dev.dominikbreu.archlens.model.ids.EntrypointId, Entrypoint> entrypointById = new HashMap<>();
        for (Entrypoint ep : model.entrypoints) {
            entrypointById.put(ep.id, ep);
        }
        for (DataFlowPath path : paths) {
            indexConsumerPath(path, entrypointById, consumerPathsByDestination, consumerPathsByChannel);
        }

        for (DataFlowPath path : paths) {
            for (DataFlowSink sink : path.sinks) {
                linkMessagingSink(sink, path, consumerPathsByDestination, consumerPathsByChannel);
            }
        }
    }

    /** Indexes a messaging consumer path by broker-qualified destination and plain channel. */
    private void indexConsumerPath(
            DataFlowPath path,
            Map<dev.dominikbreu.archlens.model.ids.EntrypointId, Entrypoint> entrypointById,
            Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByDestination,
            Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByChannel) {
        Entrypoint ep = entrypointById.get(path.entrypointId);
        if (ep == null) return;
        if (ep.type != EntrypointType.MESSAGING_CONSUMER && ep.type != EntrypointType.JMS_CONSUMER) return;
        String key = destinationKey(ep.broker, ep.channelName);
        if (key == null) return;
        consumerPathsByDestination
                .computeIfAbsent(key, ignored -> new ArrayList<>())
                .add(path.id);
        if (StringUtils.isNotBlank(ep.channelName)) {
            consumerPathsByChannel
                    .computeIfAbsent(ep.channelName.trim(), ignored -> new ArrayList<>())
                    .add(path.id);
        }
    }

    /** Links a messaging sink to matching consumer paths, with channel-only fallback for an unresolved broker. */
    private void linkMessagingSink(
            DataFlowSink sink,
            DataFlowPath path,
            Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByDestination,
            Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> consumerPathsByChannel) {
        if (sink.kind != DataFlowSink.Kind.MESSAGING && sink.kind != DataFlowSink.Kind.EVENT_BUS) return;
        String dest = firstNonBlank(sink.topic, sink.channel);
        String key = destinationKey(sink.broker, dest);
        if (key == null) return;
        // Exact broker:channel match first; fall back to channel-only when the sink's
        // broker is unresolved (null) — covers Emitter-field sites whose broker cannot
        // be determined statically (e.g. SmallRye IN_MEMORY vs null mismatch).
        List<dev.dominikbreu.archlens.model.ids.DataFlowPathId> candidates =
                consumerPathsByDestination.getOrDefault(key, List.of());
        // dest is guaranteed non-null here: destinationKey() returns null (→ early return above)
        // for a null/blank destination.
        if (candidates.isEmpty() && sink.broker == null) {
            candidates = consumerPathsByChannel.getOrDefault(dest.trim(), List.of());
        }
        for (dev.dominikbreu.archlens.model.ids.DataFlowPathId targetPathId : candidates) {
            if (!targetPathId.equals(path.id) && !sink.linkedPathIds.contains(targetPathId)) {
                sink.linkedPathIds.add(targetPathId);
            }
        }
    }

    /** Builds a normalized broker-qualified destination key, excluding blank and unresolved destinations. */
    private String destinationKey(dev.dominikbreu.archlens.model.MessagingBroker broker, String destination) {
        if (StringUtils.isBlank(destination) || "(unresolved)".equals(destination)) return null;
        String brokerKey;
        if (broker == null) {
            brokerKey = "UNKNOWN";
        } else {
            brokerKey = broker.name();
        }
        return brokerKey + ":" + destination.trim();
    }

    /** Collects cross-component fields read within a bounded inline call closure from an entrypoint. */
    private Set<dev.dominikbreu.archlens.model.ids.FieldRef> collectReachableReadFieldKeys(
            Entrypoint ep, ModelIndex index) {
        Set<dev.dominikbreu.archlens.model.ids.FieldRef> keys = new LinkedHashSet<>();
        Deque<MethodRef> stack = new ArrayDeque<>();
        Set<MethodRef> seen = new HashSet<>();
        MethodRef start = new MethodRef(ep.componentId, ep.name, ep.callable);
        stack.push(start);
        seen.add(start);
        int budget = 64;
        while (!stack.isEmpty() && budget-- > 0) {
            MethodRef current = stack.pop();
            for (FieldAccess r : index.fieldAccess.reads(current)) {
                if (r.fieldBinding instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)) {
                    keys.add(ref);
                }
            }
            for (CallEdge edge : index.callAdj.edges(current)) {
                if (!continues(edge)) continue;
                MethodRef next = new MethodRef(edge.toComponentId, edge.toMethod, edge.toCallable);
                if (seen.add(next)) stack.push(next);
            }
        }
        return keys;
    }

    /**
     * Invariant state shared across all frames of a single entrypoint's DFS.
     *
     * <p>{@code seenSinkKeys} maps each tracked name (path) to the {@link #sinkIdentityKey}s
     * already recorded for it, so a call-graph diamond that revisits a sink-bearing method
     * does not append byte-identical {@link DataFlowSink} records twice.
     */
    private record DfsContext(
            Map<String, DataFlowPath> pathsByOriginal,
            ModelIndex index,
            Set<MethodRef> onCurrentPath,
            Map<String, Integer> nodeCounters,
            Map<String, Set<String>> seenSinkKeys,
            Assumptions assumptions) {}

    /** What holds for the call chain being followed. */
    private static final class Assumptions {
        /** How many calls of the chain were assumed to run a certain implementation of an interface. */
        int implementations;
        /** How many of those were a choice among several. */
        int choices;
        /** How many functions with exact value flows were entered so far. */
        int entered;
    }

    /** Names a tracked value for readers. State is tracked with its owner, as {@code owner#name}. */
    private static String plainName(String tracked) {
        return tracked.substring(tracked.indexOf('#') + 1);
    }

    /**
     * Tells whether values continue through a call. An interface's implementation is worth following here,
     * although it may not be the one that runs; its sinks say so.
     */
    private boolean continues(CallEdge edge) {
        return traversalPolicy.canTraverseInline(edge)
                || "implementation".equals(edge.dispatch) && !traversalPolicy.isAsyncBoundary(edge);
    }

    /**
     * Normalized branch metadata attached to a topology edge.
     *
     * @param branchId identifier shared by all arms of a control-flow branch
     * @param armId identifier for the selected arm
     * @param label human-readable arm label
     */
    private record BranchTopologyMetadata(String branchId, String armId, String label) {}

    /** Traverses one method frame, recording steps and sinks before following eligible call edges. */
    private void dfs(
            DfsContext ctx,
            MethodRef at,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal,
            int depth,
            Map<String, String> resolvedCallerArgs,
            MethodRef caller) {

        ComponentId compId = at.component();
        if (ctx.onCurrentPath().contains(at) || depth > MAX_DEPTH) return;
        ctx.onCurrentPath().add(at);

        try {
            Component comp = ctx.index().components.get(compId);
            String compName = comp != null ? comp.name : compId.serialize();

            recordSteps(ctx, at, compName, currentToOriginal);
            recordPersistenceOperationSinks(ctx, at, compName, currentToOriginal, currentNodeByOriginal);
            recordOutboundSinks(
                    ctx, at, compName, currentToOriginal, currentNodeByOriginal, resolvedCallerArgs, caller);
            recordFieldWriteSinks(ctx, at, compName, depth, currentToOriginal, currentNodeByOriginal);
            traverseCallEdges(ctx, at, currentToOriginal, currentNodeByOriginal, depth);
        } finally {
            ctx.onCurrentPath().remove(at);
        }
    }

    /** Records direct persistence operations whose argument matches each currently tracked value. */
    private void recordPersistenceOperationSinks(
            DfsContext ctx,
            MethodRef at,
            String compName,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal) {
        ComponentId compId = at.component();
        List<PersistenceOperation> operations = ctx.index().persistenceOperations(at);
        for (PersistenceOperation operation : operations) {
            for (Map.Entry<String, String> e : currentToOriginal.entrySet()) {
                if (!matchesPersistenceArgument(e.getKey(), operation.argumentName)) continue;
                DataFlowPath path = ctx.pathsByOriginal().get(e.getValue());
                DataFlowSink sink = new DataFlowSink(
                        DataFlowSink.Kind.PERSISTENCE, compId, compName, operation.operation, operation.source);
                sink.entityType = operation.entityType;
                sink.persistenceUnitName = operation.persistenceUnitName;
                sink.repositoryOperation = operation.operation;
                sink.linkEvidence = operation.source != null
                        ? firstNonBlank(operation.source.derivedFrom, "entity-manager-invocation")
                        : "entity-manager-invocation";
                sink.callerComponentId = compId;
                addSinkOnce(ctx, e.getValue(), path, sink);
                recordSinkNode(ctx, path, e.getValue(), currentNodeByOriginal.get(e.getValue()), sink, null);
            }
        }
    }

    /** Matches an operation argument to a named tracked value or the wildcard seed. */
    private boolean matchesPersistenceArgument(String currentName, String argumentName) {
        return argumentName != null && ("*".equals(currentName) || currentName.equals(argumentName));
    }

    /** Appends the current method as the next linear step on every active tracked path. */
    private void recordSteps(DfsContext ctx, MethodRef at, String compName, Map<String, String> currentToOriginal) {
        Set<String> recorded = new HashSet<>();
        for (Map.Entry<String, String> e : currentToOriginal.entrySet()) {
            // Several names can stand for parts of one value.
            if (!recorded.add(e.getValue())) continue;
            DataFlowPath path = ctx.pathsByOriginal().get(e.getValue());
            path.steps.add(
                    new DataFlowStep(path.steps.size(), at.component(), compName, at.method(), plainName(e.getKey())));
        }
    }

    /**
     * Records the outbound sink sites registered for this method on every tracked path. Sites
     * carrying a caller restriction (set by {@code MessagingTopicResolver} when a wrapper site was
     * expanded per caller call site) are skipped unless {@code caller} — the DFS frame that invoked
     * this method — matches, so each caller chain only carries the topic passed at its own call
     * site instead of the union across all callers.
     */
    private void recordOutboundSinks(
            DfsContext ctx,
            MethodRef at,
            String compName,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal,
            Map<String, String> resolvedCallerArgs,
            MethodRef caller) {
        ComponentId compId = at.component();
        for (OutboundSinkSite site : ctx.index().outboundSinks.sites(at)) {
            if (site.restrictedCallerComponentId != null
                    && (caller == null
                            || !site.restrictedCallerComponentId.equals(caller.component())
                            || (site.restrictedCallerMethod != null
                                    && !site.restrictedCallerMethod.equals(caller.method()))
                            || !caller.mayBe(site.restrictedCallerCallable))) {
                continue;
            }
            String topic = site.topic != null ? resolvedCallerArgs.getOrDefault(site.topic, site.topic) : null;
            String channel = site.channel != null ? resolvedCallerArgs.getOrDefault(site.channel, site.channel) : null;
            for (Map.Entry<String, String> tracked : currentToOriginal.entrySet()) {
                if (site.sources != null && !"*".equals(tracked.getKey()) && !site.sources.contains(tracked.getKey())) {
                    continue;
                }
                String origName = tracked.getValue();
                DataFlowSink sink =
                        new DataFlowSink(site.kind, site.componentId, compName, site.calleeMethod, site.source);
                sink.channel = firstNonBlank(topic, channel);
                sink.broker = site.broker;
                sink.topic = topic;
                sink.topicPropertyKey = site.topicPropertyKey;
                sink.payloadType = site.payloadType;
                sink.linkEvidence = site.linkEvidence;
                sink.calleeQualifiedName = site.calleeQualifiedName;
                sink.callerComponentId = compId;
                DataFlowPath path = ctx.pathsByOriginal().get(origName);
                addSinkOnce(ctx, origName, path, sink);
                recordSinkNode(ctx, path, origName, currentNodeByOriginal.get(origName), sink, null);
            }
        }
    }

    /** Records qualifying field writes as store sinks owned by the resolved field component. */
    private void recordFieldWriteSinks(
            DfsContext ctx,
            MethodRef at,
            String compName,
            int depth,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal) {
        ComponentId compId = at.component();
        for (FieldAccess fw : ctx.index().fieldAccess.writes(at)) {
            Set<String> recorded = new HashSet<>();
            for (Map.Entry<String, String> e : currentToOriginal.entrySet()) {
                if (!emitsStoreSink(fw, e.getKey(), depth) || !recorded.add(e.getValue())) continue;
                ComponentId fieldOwner = fw.fieldBinding
                                instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)
                        ? ref.owner()
                        : fw.componentId;
                String fieldName = fw.fieldBinding.fieldName();
                DataFlowPath path = ctx.pathsByOriginal().get(e.getValue());
                DataFlowSink sink = new DataFlowSink(
                        DataFlowSink.Kind.STORE, fieldOwner, compName, fieldName, fw.source, fieldName, fieldOwner);
                sink.callerComponentId = compId;
                addSinkOnce(ctx, e.getValue(), path, sink);
                recordSinkNode(ctx, path, e.getValue(), currentNodeByOriginal.get(e.getValue()), sink, null);
            }
        }
    }

    /** Accepts entrypoint writes and writes whose source is tracked or cannot be resolved more precisely. */
    private boolean emitsStoreSink(FieldAccess fw, String currentName, int depth) {
        if (fw.sources != null) return "*".equals(currentName) || fw.sources.contains(currentName);
        boolean isEntrypointBody = depth == 0 && !"*".equals(currentName);
        boolean sourceMatches = matchesTracked(currentName, fw.sourceVarName)
                || matchesTracked(currentName, fw.sourceFieldName)
                || matchesTracked(currentName, fw.keyVarName);
        // When the value argument was a method invocation (or other non-trivial expression) the
        // extractor cannot resolve a source variable name, leaving both fields null.  The DFS
        // reaching this method already proves the tracked param flows through it (assign-forward),
        // so emit the STORE sink.
        boolean valueSourceUnresolvable =
                !"*".equals(currentName) && fw.sourceVarName == null && fw.sourceFieldName == null;
        return isEntrypointBody || sourceMatches || valueSourceUnresolvable;
    }

    /** Records terminal call sinks and recursively enters non-sink edges allowed by workflow policy. */
    private void traverseCallEdges(
            DfsContext ctx,
            MethodRef at,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal,
            int depth) {
        for (CallEdge edge : ctx.index().callAdj.edges(at)) {
            Component target = ctx.index().components.get(edge.toComponentId);
            if (isSink(edge, target)) {
                recordCallSinks(ctx, edge, target, currentToOriginal, currentNodeByOriginal);
            } else if (continues(edge)) {
                boolean assumed = !traversalPolicy.canTraverseInline(edge);
                boolean chosen = assumed && CallEdge.AMBIGUOUS.equals(edge.resolution);
                if (assumed) ctx.assumptions().implementations++;
                if (chosen) ctx.assumptions().choices++;
                for (Map<String, String> nextMapping : buildNextMappings(edge, currentToOriginal)) {
                    enter(ctx, at, edge, target, nextMapping, currentNodeByOriginal, depth + 1);
                }
                if (assumed) ctx.assumptions().implementations--;
                if (chosen) ctx.assumptions().choices--;
            }
        }
    }

    /** Follows the values that a call passes on into its callee. */
    private void enter(
            DfsContext ctx,
            MethodRef at,
            CallEdge edge,
            Component target,
            Map<String, String> nextMapping,
            Map<String, String> currentNodeByOriginal,
            int depth) {
        MethodRef callee = new MethodRef(edge.toComponentId, edge.toMethod, edge.toCallable);
        if (nextMapping.isEmpty() || !canEnter(ctx, callee, depth)) return;
        if (edge.valueFlow != null && ctx.assumptions().entered++ >= MAX_ENTERED) return;
        Map<String, String> nextNodeByOriginal =
                createMethodNodes(ctx, edge, target, nextMapping, currentNodeByOriginal);
        dfs(ctx, callee, nextMapping, nextNodeByOriginal, depth, edge.resolvedLiteralArgs, at);
    }

    /** Prevents recursion cycles and traversal beyond the configured depth cap. */
    private boolean canEnter(DfsContext ctx, MethodRef method, int depth) {
        return !ctx.onCurrentPath().contains(method) && depth <= MAX_DEPTH;
    }

    /** Adds a classified sink for each surviving tracked value carried into a terminal call edge. */
    private void recordCallSinks(
            DfsContext ctx,
            CallEdge edge,
            Component target,
            Map<String, String> currentToOriginal,
            Map<String, String> currentNodeByOriginal) {
        DataFlowSink.Kind sinkKind = classifySink(edge, target);
        Set<String> recorded = new HashSet<>();
        for (Map.Entry<String, String> e : currentToOriginal.entrySet()) {
            String currentName = e.getKey();
            if (!"*".equals(currentName) && edge.killedTrackedNames.contains(currentName)) continue;
            if (!"*".equals(currentName) && edge.valueFlow != null && !edge.valueFlow.containsKey(currentName))
                continue;
            String originalName = e.getValue();
            if (!recorded.add(originalName)) continue;
            DataFlowSink sink = new DataFlowSink(
                    sinkKind,
                    edge.toComponentId,
                    target != null ? target.name : edge.toComponentId.serialize(),
                    edge.toMethod,
                    edge.source);
            if (sinkKind == DataFlowSink.Kind.PERSISTENCE) {
                sink.repositoryOperation = edge.toMethod;
                sink.entityType = repositoryEntityType(target, ctx.index());
                sink.linkEvidence = "repository-call";
            }
            sink.callerComponentId = edge.fromComponentId;
            DataFlowPath path = ctx.pathsByOriginal().get(originalName);
            addSinkOnce(ctx, originalName, path, sink);
            recordSinkNode(ctx, path, originalName, currentNodeByOriginal.get(originalName), sink, edge);
        }
    }

    /** Creates callee topology nodes and edges, keyed by each path's original tracked name. */
    private Map<String, String> createMethodNodes(
            DfsContext ctx,
            CallEdge edge,
            Component target,
            Map<String, String> nextMapping,
            Map<String, String> currentNodeByOriginal) {
        Map<String, String> nextNodeByOriginal = new LinkedHashMap<>();
        String compName = target != null ? target.name : edge.toComponentId.serialize();
        for (Map.Entry<String, String> e : nextMapping.entrySet()) {
            String localName = plainName(e.getKey());
            String originalName = e.getValue();
            if (nextNodeByOriginal.containsKey(originalName)) continue;
            DataFlowPath path = ctx.pathsByOriginal().get(originalName);
            String nodeId = nextNodeId(originalName, ctx.nodeCounters());
            path.flowNodes.add(new DataFlowNode(
                    nodeId,
                    DataFlowNode.Kind.METHOD,
                    edge.toComponentId,
                    compName,
                    edge.toMethod,
                    localName,
                    edge.source));
            addTopologyEdge(path, currentNodeByOriginal.get(originalName), nodeId, edge);
            nextNodeByOriginal.put(originalName, nodeId);
        }
        return nextNodeByOriginal;
    }

    /** Adds a terminal topology node and connects it to the preceding node on the path. */
    private void recordSinkNode(
            DfsContext ctx,
            DataFlowPath path,
            String originalName,
            String fromNodeId,
            DataFlowSink sink,
            CallEdge edge) {
        String nodeId = nextNodeId(originalName, ctx.nodeCounters());
        path.flowNodes.add(new DataFlowNode(
                nodeId,
                DataFlowNode.Kind.SINK,
                sink.componentId,
                sink.componentName,
                sink.method,
                sink.fieldName,
                sink.source));
        addTopologyEdge(path, fromNodeId, nodeId, edge);
    }

    /**
     * Appends {@code sink} to {@code path.sinks} unless an identical sink was already recorded for
     * the same path. A call-graph diamond (two call routes converging on the same method) makes the
     * DFS visit a sink-bearing method once per route; without this guard each visit appends a
     * byte-identical {@link DataFlowSink}, which surfaces downstream as duplicate DataFlowSink
     * vertices and duplicate WORKFLOW_LINK edges in the projected graph. Flow-topology nodes are
     * unaffected: {@link #recordSinkNode} still runs per route so every branch arm terminates at a
     * sink node.
     *
     * @param ctx          DFS context holding the per-path identity keys recorded so far
     * @param originalName tracked-name key identifying the path within this trace
     * @param path         path the sink belongs to
     * @param sink         fully populated candidate sink record
     */
    private void addSinkOnce(DfsContext ctx, String originalName, DataFlowPath path, DataFlowSink sink) {
        if (ctx.assumptions().implementations > 0) {
            sink.linkEvidence = sink.linkEvidence == null ? ASSUMED : sink.linkEvidence + "+" + ASSUMED;
            if (sink.source != null) {
                double most = ctx.assumptions().choices > 0 ? 0.4 : 0.6;
                sink.source = new SourceInfo(
                        sink.source.file,
                        sink.source.line,
                        sink.source.derivedFrom,
                        Math.min(sink.source.confidence, most));
            }
        }
        Set<String> seen = ctx.seenSinkKeys().computeIfAbsent(originalName, ignored -> new HashSet<>());
        if (seen.add(sinkIdentityKey(sink))) {
            path.sinks.add(sink);
        }
    }

    /**
     * Builds a key over every identity-bearing field of a sink; equal keys mean the records are
     * indistinguishable duplicates (same kind, target, destination, and source location).
     *
     * @param s the sink to fingerprint
     * @return identity key for duplicate suppression within a single path
     */
    private static String sinkIdentityKey(DataFlowSink s) {
        return String.join(
                "|",
                String.valueOf(s.kind),
                s.componentId != null ? s.componentId.serialize() : "",
                String.valueOf(s.method),
                String.valueOf(s.channel),
                String.valueOf(s.topic),
                s.broker != null ? s.broker.name() : "",
                String.valueOf(s.topicPropertyKey),
                String.valueOf(s.payloadType),
                String.valueOf(s.entityType),
                String.valueOf(s.persistenceUnitName),
                String.valueOf(s.repositoryOperation),
                String.valueOf(s.linkEvidence),
                String.valueOf(s.calleeQualifiedName),
                s.callerComponentId != null ? s.callerComponentId.serialize() : "",
                String.valueOf(s.fieldName),
                s.fieldOwnerComponentId != null ? s.fieldOwnerComponentId.serialize() : "",
                s.source != null ? s.source.file + ":" + s.source.line : "");
    }

    /** Adds a topology edge and materializes any branch and arm metadata referenced by its call edge. */
    private void addTopologyEdge(DataFlowPath path, String fromNodeId, String toNodeId, CallEdge edge) {
        if (fromNodeId == null) return;
        BranchTopologyMetadata branch = branchTopologyMetadata(edge);
        if (branch != null) {
            ensureBranch(path, edge, branch, toNodeId);
        }
        path.flowEdges.add(new DataFlowEdge(
                fromNodeId,
                toNodeId,
                edgeKind(edge),
                branch != null ? branch.branchId : null,
                branch != null ? branch.armId : null,
                branch != null ? branch.label : null));
    }

    /** Normalizes optional call-edge branch fields and synthesizes a stable arm identifier when needed. */
    private BranchTopologyMetadata branchTopologyMetadata(CallEdge edge) {
        if (edge == null || StringUtils.isBlank(edge.branchGroupId)) return null;
        String label = branchLabel(edge);
        return new BranchTopologyMetadata(
                edge.branchGroupId, firstNonBlank(edge.branchArmId, edge.branchGroupId + ":" + label), label);
    }

    /** Creates a branch and arm once, retaining the first topology node reached by that arm. */
    private void ensureBranch(
            DataFlowPath path, CallEdge edge, BranchTopologyMetadata branchMetadata, String entryNodeId) {
        DataFlowBranch branch = path.branches.stream()
                .filter(existing -> branchMetadata.branchId.equals(existing.id))
                .findFirst()
                .orElseGet(() -> {
                    DataFlowBranch created = new DataFlowBranch();
                    created.id = branchMetadata.branchId;
                    created.kind = branchKind(edge.controlFlowKind);
                    created.source = edge.controlSource;
                    path.branches.add(created);
                    return created;
                });

        boolean armExists = branch.arms.stream().anyMatch(arm -> branchMetadata.armId.equals(arm.id));
        if (!armExists) {
            branch.arms.add(new DataFlowBranchArm(
                    branchMetadata.armId, branchMetadata.branchId, branchMetadata.label, entryNodeId));
        }
    }

    /** Maps call-edge control metadata to unconditional, conditional, or exception topology edges. */
    private DataFlowEdge.Kind edgeKind(CallEdge edge) {
        if (edge == null || StringUtils.isBlank(edge.branchGroupId)) return DataFlowEdge.Kind.UNCONDITIONAL;
        if (edge.controlFlowKind == CallEdge.ControlFlowKind.CATCH
                || edge.controlFlowKind == CallEdge.ControlFlowKind.FINALLY) {
            return DataFlowEdge.Kind.EXCEPTION;
        }
        return DataFlowEdge.Kind.CONDITIONAL;
    }

    /** Groups detailed call-edge control-flow kinds into data-flow branch categories. */
    private DataFlowBranch.Kind branchKind(CallEdge.ControlFlowKind kind) {
        return switch (kind) {
            case SWITCH_CASE, SWITCH_DEFAULT -> DataFlowBranch.Kind.SWITCH;
            case TERNARY_THEN, TERNARY_ELSE -> DataFlowBranch.Kind.TERNARY;
            case CATCH, FINALLY -> DataFlowBranch.Kind.TRY;
            case IF_THEN, IF_ELSE, UNCONDITIONAL -> DataFlowBranch.Kind.IF;
        };
    }

    // CallGraphExtractor always sets a non-blank branchLabel today, so this fallback never
    // fires for its output — it exists for any other CallEdge producer (alternate-language
    // extractor, hand-built/cached edge) that sets branchGroupId/controlFlowKind but omits
    // the label. See DataFlowTracerTest.topologyEdgesReferenceSynthesizedBranchArmIds.
    /** Returns the extracted branch label or a control-kind-specific fallback. */
    private String branchLabel(CallEdge edge) {
        if (StringUtils.isNotBlank(edge.branchLabel)) return edge.branchLabel;
        return switch (edge.controlFlowKind) {
            case IF_THEN, TERNARY_THEN -> "then";
            case IF_ELSE, TERNARY_ELSE -> "else";
            case SWITCH_DEFAULT -> "default";
            case CATCH -> "catch";
            case FINALLY -> "finally";
            case SWITCH_CASE -> "case";
            case UNCONDITIONAL -> "branch";
        };
    }

    /** Allocates the next path-local sequential topology node identifier. */
    private String nextNodeId(String originalName, Map<String, Integer> nodeCounters) {
        int next = nodeCounters.getOrDefault(originalName, 0) + 1;
        nodeCounters.put(originalName, next);
        return "n" + next;
    }

    /**
     * Translates active caller names to callee names. If two values reach the same parameter, each is
     * followed on its own.
     */
    private List<Map<String, String>> buildNextMappings(CallEdge edge, Map<String, String> currentToOriginal) {
        if (edge.valueFlow == null) return List.of(buildNextMapping(edge, currentToOriginal));
        List<Map<String, String>> mappings = new ArrayList<>();
        currentToOriginal.forEach((name, original) -> {
            Set<String> next = new LinkedHashSet<>();
            // The entrypoint as a whole, and state, are there wherever code runs.
            if ("*".equals(name) || name.contains("#")) next.add(name);
            next.addAll(edge.valueFlow.getOrDefault(name, Set.of()));
            for (String parameter : next) {
                Map<String, String> free = mappings.stream()
                        .filter(mapping -> original.equals(mapping.getOrDefault(parameter, original)))
                        .findFirst()
                        .orElse(null);
                if (free == null) mappings.add(free = new LinkedHashMap<>());
                free.put(parameter, original);
            }
        });
        return mappings;
    }

    /** Translates active caller names to callee names while retaining their original path keys. */
    private Map<String, String> buildNextMapping(CallEdge edge, Map<String, String> currentToOriginal) {
        Map<String, String> nextMapping = new LinkedHashMap<>();
        boolean mapsAnyTrackedName = currentToOriginal.keySet().stream()
                .filter(name -> !"*".equals(name))
                .anyMatch(edge.paramMapping::containsKey);
        for (Map.Entry<String, String> e : currentToOriginal.entrySet()) {
            String currentName = e.getKey();
            if (dropsTrackedName(edge, currentName, mapsAnyTrackedName)) continue;
            String nextName = "*".equals(currentName) ? "*" : edge.paramMapping.getOrDefault(currentName, currentName);
            nextMapping.put(nextName, e.getValue());
        }
        return nextMapping;
    }

    /** Drops killed, unmapped sibling, and unrelated receiver-local values at a call boundary. */
    private boolean dropsTrackedName(CallEdge edge, String currentName, boolean mapsAnyTrackedName) {
        if ("*".equals(currentName)) return false;
        if (edge.killedTrackedNames.contains(currentName)) return true;
        if (mapsAnyTrackedName && !edge.paramMapping.containsKey(currentName)) return true;
        return !edge.paramMapping.containsKey(currentName)
                && edge.paramMapping.isEmpty()
                && edge.receiverLocalName != null
                && !edge.receiverLocalName.equals(currentName);
    }

    /** Returns the first nonblank candidate, otherwise the second candidate unchanged. */
    private String firstNonBlank(String first, String second) {
        if (StringUtils.isNotBlank(first)) return first;
        return second;
    }

    /** Compares a concrete tracked name with a resolved source name, excluding wildcard tracking. */
    private boolean matchesTracked(String trackedName, String sourceVarName) {
        if ("*".equals(trackedName) || sourceVarName == null) return false;
        return trackedName.equals(sourceVarName);
    }

    /** Collects simple field names read in a bounded inline call closure for seed generation. */
    private Set<String> collectReachableReadFields(Entrypoint ep, ModelIndex index) {
        Set<String> fields = new LinkedHashSet<>();
        Deque<MethodRef> stack = new ArrayDeque<>();
        Set<MethodRef> seen = new HashSet<>();
        MethodRef start = new MethodRef(ep.componentId, ep.name, ep.callable);
        stack.push(start);
        seen.add(start);
        int budget = 64;
        while (!stack.isEmpty() && budget-- > 0) {
            MethodRef current = stack.pop();
            for (FieldAccess r : index.fieldAccess.reads(current)) {
                fields.add(trackedName(r, index));
            }
            for (CallEdge edge : index.callAdj.edges(current)) {
                if (!continues(edge)) continue;
                MethodRef next = new MethodRef(edge.toComponentId, edge.toMethod, edge.toCallable);
                if (seen.add(next)) stack.push(next);
            }
        }
        return fields;
    }

    private static String trackedName(FieldAccess read, ModelIndex index) {
        if (read.fieldBinding instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)) {
            Component owner = index.components.get(ref.owner());
            if (owner != null && "kotlin".equals(owner.language)) {
                return ref.owner().serialize() + "#" + ref.fieldName();
            }
        }
        return read.fieldBinding.fieldName();
    }

    /** Recognizes explicit messaging/event-bus calls and calls into configured sink component types. */
    private boolean isSink(CallEdge edge, Component target) {
        if (MESSAGING.equals(edge.callKind) || "event-bus".equals(edge.callKind)) return true;
        return target != null && SINK_TYPES.contains(target.type);
    }

    /** Classifies a terminal call using call kind, target stereotypes, and component type. */
    private DataFlowSink.Kind classifySink(CallEdge edge, Component target) {
        if ("event-bus".equals(edge.callKind)) return DataFlowSink.Kind.EVENT_BUS;
        if (MESSAGING.equals(edge.callKind)) return DataFlowSink.Kind.MESSAGING;
        if (target == null) return DataFlowSink.Kind.UNKNOWN;
        if (hasStereotype(target, "object-storage")) return DataFlowSink.Kind.OBJECT_STORAGE;
        if (hasStereotype(target, "file-outbound")) return DataFlowSink.Kind.FILE_OUTBOUND;
        return switch (target.type) {
            case REPOSITORY -> DataFlowSink.Kind.PERSISTENCE;
            case HTTP_CLIENT -> isMsgClient(target) ? DataFlowSink.Kind.MESSAGING : DataFlowSink.Kind.HTTP_OUTBOUND;
            case CDI_EVENT_PRODUCER -> DataFlowSink.Kind.EVENT_BUS;
            default -> DataFlowSink.Kind.UNKNOWN;
        };
    }

    /** Reports whether an HTTP-client component is stereotyped as a messaging client. */
    private boolean isMsgClient(Component c) {
        return hasStereotype(c, MESSAGING);
    }

    /** Safely checks a component's optional stereotype collection. */
    private boolean hasStereotype(Component c, String stereotype) {
        return c != null && c.stereotypes != null && c.stereotypes.contains(stereotype);
    }

    // Pure request-response entrypoints are triggered by a client call, never by DB state changes,
    // so they can never be the downstream consumer of a persistence handoff.
    // SSE and WebSocket are intentionally excluded from this set because they support server-push
    // (a DB state change can drive a push to connected clients).
    private static final Set<EntrypointType> PERSISTENCE_HANDOFF_EXCLUDED_TARGETS = Set.of(
            EntrypointType.REST_ENDPOINT,
            EntrypointType.RMI_ENDPOINT,
            EntrypointType.GRPC_METHOD,
            EntrypointType.EJB_BUSINESS_METHOD,
            EntrypointType.MAIN_METHOD,
            EntrypointType.UNKNOWN);

    /** Links repository write sinks to eligible paths that read the same inferred entity type. */
    private void linkPersistenceWritesToReaders(List<DataFlowPath> paths, ArchitectureModel model) {
        Map<dev.dominikbreu.archlens.model.ids.EntrypointId, Entrypoint> entrypointById = new HashMap<>();
        for (Entrypoint ep : model.entrypoints) {
            entrypointById.put(ep.id, ep);
        }

        Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> readPathsByEntity =
                indexPersistenceReadPaths(paths, entrypointById);
        for (DataFlowPath path : paths) {
            for (DataFlowSink sink : path.sinks) {
                linkPersistenceWriteSink(sink, path, readPathsByEntity);
            }
        }
    }

    /** Indexes persistence-read paths by entity, excluding request-driven entrypoint kinds. */
    private Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> indexPersistenceReadPaths(
            List<DataFlowPath> paths, Map<dev.dominikbreu.archlens.model.ids.EntrypointId, Entrypoint> entrypointById) {
        Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> readPathsByEntity = new HashMap<>();
        for (DataFlowPath path : paths) {
            Entrypoint ep = entrypointById.get(path.entrypointId);
            if (ep != null && PERSISTENCE_HANDOFF_EXCLUDED_TARGETS.contains(ep.type)) continue;
            indexReadPathSinks(path, readPathsByEntity);
        }
        return readPathsByEntity;
    }

    /** Adds one path to the entity index for each persistence read sink it contains. */
    private void indexReadPathSinks(
            DataFlowPath path, Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> readPathsByEntity) {
        for (DataFlowSink sink : path.sinks) {
            if (sink.kind != DataFlowSink.Kind.PERSISTENCE) continue;
            if (!isReadOperation(sink.repositoryOperation)) continue;
            if (sink.entityType == null) continue;
            readPathsByEntity
                    .computeIfAbsent(sink.entityType, ignored -> new ArrayList<>())
                    .add(path.id);
        }
    }

    /** Adds other paths reading the same entity to a persistence write sink. */
    private void linkPersistenceWriteSink(
            DataFlowSink sink,
            DataFlowPath path,
            Map<String, List<dev.dominikbreu.archlens.model.ids.DataFlowPathId>> readPathsByEntity) {
        if (sink.kind != DataFlowSink.Kind.PERSISTENCE) return;
        if (!isWriteOperation(sink.repositoryOperation)) return;
        if (sink.entityType == null) return;
        for (dev.dominikbreu.archlens.model.ids.DataFlowPathId targetPathId :
                readPathsByEntity.getOrDefault(sink.entityType, List.of())) {
            if (!targetPathId.equals(path.id) && !sink.linkedPathIds.contains(targetPathId)) {
                sink.linkedPathIds.add(targetPathId);
                sink.linkEvidence = "repository-entity-match";
            }
        }
    }

    /** Infers a repository's entity through naming/package conventions and simple-name fallback lookup. */
    private String repositoryEntityType(Component target, ModelIndex index) {
        if (target == null || target.name == null) return null;
        String entity = target.name;
        if (entity.startsWith("I")) entity = entity.substring(1);
        if (entity.endsWith("Repository")) entity = entity.substring(0, entity.length() - "Repository".length());
        if (entity.isBlank()) return null;
        String qn = target.qualifiedName;
        int repoIndex = qn == null ? -1 : qn.lastIndexOf(".repository.");
        if (repoIndex >= 0) {
            String basePackage = qn.substring(0, repoIndex);
            String candidate = basePackage + ".model." + entity;
            if (index.components.get(ComponentId.of(candidate)) != null) return candidate;
            String withEntitySuffix = candidate + "Entity";
            if (index.components.get(ComponentId.of(withEntitySuffix)) != null) return withEntitySuffix;
            String resolved = index.entityIndex.resolve(basePackage, entity);
            if (resolved != null) return resolved;
        }
        // Neither the repository nor the entity has to sit in a conventionally named package.
        return index.entityIndex.resolveBySimpleName(entity);
    }

    /** Recognizes repository writes by {@code save} and {@code delete} method prefixes. */
    private boolean isWriteOperation(String method) {
        if (method == null) return false;
        return method.startsWith("save") || method.startsWith("delete");
    }

    /** Recognizes repository reads by conventional finder, getter, reader, and existence prefixes. */
    private boolean isReadOperation(String method) {
        if (method == null) return false;
        return method.startsWith("find")
                || method.startsWith("get")
                || method.startsWith("read")
                || method.startsWith("exists");
    }
}
