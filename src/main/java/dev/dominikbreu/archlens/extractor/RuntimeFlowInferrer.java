package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.*;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import dev.dominikbreu.archlens.workflow.WorkflowTraversalPolicy;
import java.util.*;

/**
 * Infers a reduced runtime flow for a given entry point.
 *
 * <p>When {@code model.callEdges} is populated (after a full index run), the inferrer
 * performs a DFS over actual method-call edges starting from the entrypoint method.
 * Each step's {@code via} field reflects the real called-method name.
 *
 * <p>Falls back to BFS over injection-dependency edges when no call graph is available
 * (e.g., cached models from before the call-graph pass was introduced).
 */
public class RuntimeFlowInferrer {

    private final WorkflowTraversalPolicy traversalPolicy;

    /** Creates a runtime flow inferrer using default component filtering. */
    public RuntimeFlowInferrer() {
        this(new WorkflowTraversalPolicy());
    }

    /**
     * Creates an inferrer with the given traversal policy.
     *
     * @param traversalPolicy the policy controlling which call edges are followed
     */
    public RuntimeFlowInferrer(WorkflowTraversalPolicy traversalPolicy) {
        this.traversalPolicy = traversalPolicy;
    }

    /**
     * Infers a runtime flow for the given entrypoint reference.
     *
     * @param entrypointRef entrypoint id, name, path, or partial identifier
     * @param maxDepth      maximum traversal depth
     * @param model         architecture model to search
     * @return inferred runtime flow, or null when the entrypoint is not found
     */
    public RuntimeFlow infer(String entrypointRef, int maxDepth, ArchitectureModel model) {
        return infer(entrypointRef, maxDepth, model, ModelIndex.build(model));
    }

    /**
     * Infers a runtime flow for the given entrypoint reference using a pre-built index.
     *
     * @param entrypointRef entrypoint id, name, path, or partial identifier
     * @param maxDepth maximum traversal depth
     * @param model architecture model to search
     * @param index pre-built model index for efficient lookups
     * @return inferred runtime flow, or null when the entrypoint is not found
     */
    public RuntimeFlow infer(String entrypointRef, int maxDepth, ArchitectureModel model, ModelIndex index) {
        return infer(findEntrypoint(entrypointRef, model), maxDepth, model, index);
    }

    /**
     * Infers a runtime flow for an already-resolved entrypoint.
     *
     * <p>Callers that hold the {@link Entrypoint} must use this overload rather than serializing
     * the id and letting {@link #findEntrypoint} resolve it again: ref resolution is deliberately
     * fuzzy, so a round-trip through a string can land on a different entrypoint and give two of
     * them the same flow id.
     *
     * @param entrypoint the entrypoint to trace, or {@code null}
     * @param maxDepth maximum traversal depth
     * @param model architecture model to search
     * @param index pre-built model index for efficient lookups
     * @return inferred runtime flow, or {@code null} when {@code entrypoint} is null
     */
    public RuntimeFlow infer(Entrypoint entrypoint, int maxDepth, ArchitectureModel model, ModelIndex index) {
        if (entrypoint == null) return null;

        if (model.callEdges.isEmpty()) {
            return inferFromDependencies(entrypoint, maxDepth, index);
        } else {
            return inferFromCallGraph(entrypoint, maxDepth, index);
        }
    }

    // ── call-graph DFS ────────────────────────────────────────────────────────

    private RuntimeFlow inferFromCallGraph(Entrypoint ep, int maxDepth, ModelIndex index) {
        RuntimeFlow flow = new RuntimeFlow();
        flow.id = "flow:" + ep.id.serialize();
        flow.entrypointId = ep.id;

        Set<MethodRef> visitedMethods = new LinkedHashSet<>();
        Set<ComponentId> visitedComps = new LinkedHashSet<>();
        Set<String> visitedEdges = new LinkedHashSet<>();

        dfsCallGraph(
                new MethodRef(ep.componentId, ep.name, ep.callable),
                entrypointVia(ep),
                null,
                0,
                maxDepth,
                false,
                index,
                visitedMethods,
                visitedComps,
                visitedEdges,
                flow);

        return flow;
    }

    private void dfsCallGraph(
            MethodRef at,
            String via,
            ComponentId fromCompId,
            int depth,
            int maxDepth,
            boolean launched,
            ModelIndex index,
            Set<MethodRef> visitedMethods,
            Set<ComponentId> visitedComps,
            Set<String> visitedEdges,
            RuntimeFlow flow) {
        ComponentId compId = at.component();
        String method = at.method();
        Component comp = index.components.get(compId);
        boolean visible = traversalPolicy.isHumanVisible(comp);

        if (!visitedComps.contains(compId)) {
            visitedComps.add(compId);
            if (visible) {
                flow.steps.add(
                        new RuntimeFlowStep(flow.steps.size(), compId, comp.name, comp.type.name(), via, method));
            }
        }

        // Record the edge regardless of whether this node was already visited — multiple
        // callers (e.g. RandomPlayer and SimplePlayer both calling Strategy) must each
        // produce their own edge even if the target's subtree is only traversed once.
        if (fromCompId != null && visible) {
            String edgeKey = fromCompId.serialize() + "->" + compId.serialize() + "|" + via;
            if (visitedEdges.add(edgeKey)) {
                flow.edges.add(new RuntimeFlow.FlowEdge(fromCompId, compId, via));
            }
        }

        if (visitedMethods.contains(at) || depth > maxDepth) return;
        visitedMethods.add(at);
        ComponentId nextFromCompId;

        if (visible) {
            nextFromCompId = compId;
        } else {
            nextFromCompId = fromCompId;
        }
        for (CallEdge edge : index.callAdj.edges(at)) {
            if (!traversalPolicy.canTraverseInline(edge)) continue;
            // What a coroutine calls is where its launch shows between components.
            boolean alongside = edge.execution == CallEdge.Execution.LAUNCHED
                    || launched && edge.toComponentId.equals(edge.fromComponentId);
            boolean calledAlongside = alongside || launched;
            dfsCallGraph(
                    new MethodRef(edge.toComponentId, edge.toMethod, edge.toCallable),
                    WorkflowTraversalPolicy.readableMethod(edge.toMethod) + (calledAlongside ? " (launched)" : ""),
                    nextFromCompId,
                    depth + 1,
                    maxDepth,
                    alongside,
                    index,
                    visitedMethods,
                    visitedComps,
                    visitedEdges,
                    flow);
        }
    }

    // ── injection-dependency BFS (fallback) ───────────────────────────────────

    private RuntimeFlow inferFromDependencies(Entrypoint ep, int maxDepth, ModelIndex index) {
        RuntimeFlow flow = new RuntimeFlow();
        flow.id = "flow:" + ep.id.serialize();
        flow.entrypointId = ep.id;

        DependencyWalk walk =
                new DependencyWalk(new LinkedHashSet<>(), new ArrayDeque<>(), new HashMap<>(), new HashMap<>());

        String epCompId = ep.componentId.serialize();
        walk.queue().add(new String[] {epCompId, null});
        walk.depths().put(epCompId, 0);
        walk.viaForNode().put(epCompId, entrypointVia(ep));

        while (!walk.queue().isEmpty()) {
            String[] entry = walk.queue().poll();
            String compIdStr = entry[0];
            String fromCompIdStr = entry[1];

            int depth = walk.depths().getOrDefault(compIdStr, 0);
            if (walk.visited().contains(compIdStr) || depth > maxDepth) continue;

            walk.visited().add(compIdStr);

            Component comp = index.components.get(ComponentId.of(compIdStr));
            boolean visible = traversalPolicy.isHumanVisible(comp);
            if (visible) {
                addVisibleStep(flow, compIdStr, comp, fromCompIdStr, walk.viaForNode());
            }
            enqueueNeighbors(index, compIdStr, fromCompIdStr, visible, depth, walk);
        }

        return flow;
    }

    /** Invariant BFS state: {@code [compId, fromCompId]} entries threaded through the walk. */
    private record DependencyWalk(
            Set<String> visited, Deque<String[]> queue, Map<String, Integer> depths, Map<String, String> viaForNode) {}

    private void addVisibleStep(
            RuntimeFlow flow, String compIdStr, Component comp, String fromCompIdStr, Map<String, String> viaForNode) {
        String via = viaForNode.getOrDefault(compIdStr, "call");
        flow.steps.add(new RuntimeFlowStep(
                flow.steps.size(), ComponentId.of(compIdStr), comp.name, comp.type.name(), via, null));
        if (fromCompIdStr != null) {
            flow.edges.add(new RuntimeFlow.FlowEdge(ComponentId.of(fromCompIdStr), ComponentId.of(compIdStr), via));
        }
    }

    private void enqueueNeighbors(
            ModelIndex index, String compIdStr, String fromCompIdStr, boolean visible, int depth, DependencyWalk walk) {
        for (Map.Entry<ComponentId, String> next :
                index.depAdj.targets(ComponentId.of(compIdStr)).entrySet()) {
            String nextId = next.getKey().serialize();
            if (!walk.visited().contains(nextId)) {
                walk.depths().put(nextId, depth + 1);
                walk.viaForNode().put(nextId, next.getValue());
                walk.queue().add(new String[] {nextId, visible ? compIdStr : fromCompIdStr});
            }
        }
    }

    private String entrypointVia(Entrypoint ep) {
        if (ep.channelName != null) return ep.channelName;
        if (ep.httpMethod != null && ep.path != null) return ep.httpMethod + " " + ep.path;
        if (ep.path != null) return ep.path;
        if (ep.type != null) {
            return ep.type.name().toLowerCase();
        } else {
            return "trigger";
        }
    }

    private static final List<String> HTTP_METHODS =
            List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    /**
     * Extracts the HTTP method from a ref of the form {@code "GET /path"}.
     * Returns null for plain paths or name-based refs.
     *
     * @param ref the entrypoint ref string
     * @return the HTTP method string, or {@code null} if not an HTTP method ref
     */
    public static String extractMethodFromRef(String ref) {
        if (ref == null) return null;
        String upper = ref.toUpperCase();
        for (String m : HTTP_METHODS) {
            if (upper.startsWith(m + " /")) return m;
        }
        return null;
    }

    /**
     * Strips the leading {@code "METHOD "} prefix from a ref, returning the bare path.
     * Returns the original ref unchanged when no HTTP method prefix is present.
     *
     * @param ref the entrypoint ref string
     * @return the path portion, or the original ref if no HTTP method prefix is present
     */
    public static String extractPathFromRef(String ref) {
        String method = extractMethodFromRef(ref);
        if (method != null) {
            return ref.substring(method.length() + 1);
        } else {
            return ref;
        }
    }

    /**
     * Returns true if the entrypoint path starts with the given ref path.
     *
     * @param epPath the entrypoint URL path
     * @param ref the ref path to match against
     * @return true if the entrypoint path begins with the ref (case-insensitive prefix match)
     */
    public static boolean pathPrefixMatches(String epPath, String ref) {
        if (epPath == null || ref == null) return false;
        if (!ref.startsWith("/")) return false;
        String lp = epPath.toLowerCase();
        String lr = ref.toLowerCase();
        // Once the ref already carries a path variable it is specific enough that only
        // exact matching is correct.  Without this guard, /absence/{id} would also match
        // /absence/{id}/cancel because that ep path starts with the ref + "/".
        if (lr.contains("{")) return lp.equals(lr);
        return lp.equals(lr) || lp.startsWith(lr + "/") || lp.startsWith(lr + "{");
    }

    /**
     * Finds an entrypoint by id, name, path, or partial identifier.
     *
     * @param ref entrypoint reference
     * @param model architecture model to search
     * @return matching entrypoint, or null when none matches
     */
    public Entrypoint findEntrypoint(String ref, ArchitectureModel model) {
        String method = extractMethodFromRef(ref);
        String pathRef = extractPathFromRef(ref);

        Entrypoint nameCandidate = null;
        Entrypoint containsCandidate = null;
        Entrypoint pathCandidate = null;
        Entrypoint prefixCandidate = null;
        for (Entrypoint ep : model.entrypoints) {
            // Non-path exact matches (id / name) apply only when no HTTP method is specified.
            if (method == null) {
                // An exact id identifies exactly one entrypoint, so it can return immediately.
                // Every weaker match is only remembered: the whole list must be scanned before
                // falling back, because one serialized id can be a prefix of another
                // ("…#get:GET:/absence" inside "…#get:GET:/absence/{id}"). Returning the first
                // containment hit gave both entrypoints the same resolution, and therefore the
                // same runtime-flow id.
                if (ep.id.serialize().equals(ref)) {
                    return ep;
                }
                if (nameCandidate == null && Objects.equals(ep.name, ref)) {
                    nameCandidate = ep;
                }
                if (containsCandidate == null
                        && ref != null
                        && ep.id.serialize().contains(ref)) {
                    containsCandidate = ep;
                }
            }
            // When an HTTP method is present, skip endpoints with a different method.
            if (method != null && !method.equalsIgnoreCase(ep.httpMethod)) {
                continue;
            }
            if (pathCandidate == null && ep.path != null && ep.path.equalsIgnoreCase(pathRef)) {
                pathCandidate = ep;
            }
            if (prefixCandidate == null && pathPrefixMatches(ep.path, pathRef)) {
                prefixCandidate = ep;
            }
        }
        // Exact matches of any kind outrank the fuzzy ones; a prefix match is the last resort.
        if (nameCandidate != null) return nameCandidate;
        if (pathCandidate != null) return pathCandidate;
        if (containsCandidate != null) return containsCandidate;
        return prefixCandidate;
    }
}
