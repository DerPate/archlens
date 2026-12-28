package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder.Chain;
import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder.Segment;
import dev.dominikbreu.archlens.extractor.RuntimeFlowInferrer;
import dev.dominikbreu.archlens.model.DataFlowPath;
import dev.dominikbreu.archlens.model.DataFlowSink;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.renderer.MermaidPipelineRenderer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP tool that renders end-to-end pipeline chains stitched across entrypoints by
 * traversing {@link DataFlowSink#linkedPathIds}.
 */
public class RenderPipelineTool {

    private static final Set<EntrypointType> LIFECYCLE_TYPES =
            Set.of(EntrypointType.CDI_EVENT_OBSERVER, EntrypointType.MAIN_METHOD, EntrypointType.RMI_ENDPOINT);

    private final ModelCache cache;
    private final MermaidPipelineRenderer renderer = new MermaidPipelineRenderer();

    /**
     * Creates the tool.
     *
     * @param cache shared model cache
     */
    public RenderPipelineTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Renders a Mermaid pipeline diagram for the requested entrypoint or all pipelines.
     *
     * @param args tool arguments (optional {@code entrypointName}, {@code channel}, {@code maxDepth},
     *     {@code maxChains} and {@code includeLifecycle})
     * @return Mermaid diagram text (or an error/diagnostic message), plus a {diagramType} marker
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            if (!graph.isIndexed()) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");
            if (!graph.hasCallGraph()) {
                return ToolResult.error(
                        "No call-graph data available. Re-index the workspace to enable pipeline rendering.");
            }

            int maxChains = ToolArgs.getInt(args, "maxChains", 5);
            int maxDepth = ToolArgs.getInt(args, "maxDepth", Integer.MAX_VALUE);
            if (maxDepth < 1) return ToolResult.error("Error: 'maxDepth' must be at least 1.");
            boolean includeLifecycle = ToolArgs.getBool(args, "includeLifecycle", false);
            String epFilter = ToolArgs.getString(args, "entrypointName");
            String channelFilter = ToolArgs.getString(args, "channel");

            List<Chain> chains = graph.allPipelineChains();
            if (chains.isEmpty()) {
                return ToolResult.textOnly(diagnosticFromGraph(graph));
            }

            List<Chain> candidates = filterCandidates(chains, includeLifecycle, epFilter, channelFilter);
            List<Chain> filtered = selectDiverse(candidates, maxChains);

            if (filtered.isEmpty()) {
                return ToolResult.textOnly("No pipeline chains matched the given filters.");
            }
            return new ToolResult(renderChains(filtered, maxDepth, graph), Map.of("diagramType", "mermaid"));
        } catch (Exception e) {
            return ToolResult.error("Error rendering pipeline: " + e.getMessage());
        }
    }

    private List<Chain> filterCandidates(
            List<Chain> chains, boolean includeLifecycle, String epFilter, String channelFilter) {
        List<Chain> candidates = new ArrayList<>();
        for (Chain c : chains) {
            if (!includeLifecycle && isLifecycleChain(c)) continue;
            if (epFilter != null && !rootMatches(c, epFilter)) continue;
            if (channelFilter != null && !chainHasChannel(c, channelFilter)) continue;
            candidates.add(c);
        }
        return candidates;
    }

    private String renderChains(List<Chain> filtered, int maxDepth, GraphQuery graph) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < filtered.size(); i++) {
            Chain whole = filtered.get(i);
            Chain c = firstSegments(whole, maxDepth);
            Segment root = c.segments.getFirst();
            String rootEpId;
            if (root.entrypoint != null) {
                rootEpId = root.entrypoint.id.serialize();
            } else if (root.path.entrypointId != null) {
                rootEpId = root.path.entrypointId.serialize();
            } else {
                rootEpId = "";
            }
            out.append("%% chain ")
                    .append(i + 1)
                    .append(": root=")
                    .append(rootEpId)
                    .append(" segments=")
                    .append(c.segments.size())
                    .append("\n");
            if (whole.limited) {
                out.append("%% limited: more pipelines start here than are listed; those listed show every handoff\n");
            }
            if (c.segments.size() < whole.segments.size()) {
                out.append("%% truncated: ")
                        .append(c.segments.size())
                        .append(" of ")
                        .append(whole.segments.size())
                        .append(" segments; pass a larger maxDepth for the rest\n");
            }
            out.append(renderer.render(c, graph));
            if (i < filtered.size() - 1) out.append("\n");
        }
        return out.toString();
    }

    /** Returns the chain's first {@code count} segments, or the chain itself when it has no more. */
    private static Chain firstSegments(Chain chain, int count) {
        if (chain.segments.size() <= count) return chain;
        Chain first = new Chain();
        first.limited = chain.limited;
        first.segments.addAll(chain.segments.subList(0, count));
        return first;
    }

    private boolean isLifecycleChain(Chain c) {
        if (c.segments.isEmpty()) return false;
        Segment first = c.segments.getFirst();
        Entrypoint ep = first.entrypoint;
        if (ep != null) return LIFECYCLE_TYPES.contains(ep.type);
        // Fallback: check entrypoint ID suffix when entrypoint object is not in the model index.
        String epId =
                first.path != null && first.path.entrypointId != null ? first.path.entrypointId.serialize() : null;
        return epId != null && epId.endsWith(":observer");
    }

    private boolean rootMatches(Chain c, String filter) {
        if (c.segments.isEmpty()) return false;
        Segment root = c.segments.getFirst();
        Entrypoint ep = root.entrypoint;
        String method = RuntimeFlowInferrer.extractMethodFromRef(filter);
        String pathFilter = RuntimeFlowInferrer.extractPathFromRef(filter);
        String lower = pathFilter.toLowerCase();
        if (ep == null)
            return root.path != null
                    && root.path.entrypointId != null
                    && root.path.entrypointId.serialize().toLowerCase().contains(lower);
        if (method != null && !method.equalsIgnoreCase(ep.httpMethod)) return false;
        if (ep.name != null && ep.name.toLowerCase().contains(lower)) return true;
        if (RuntimeFlowInferrer.pathPrefixMatches(ep.path, pathFilter)) return true;
        if (ep.channelName != null && ep.channelName.toLowerCase().contains(lower)) return true;
        return ep.id != null && ep.id.serialize().toLowerCase().contains(lower);
    }

    private boolean chainHasChannel(Chain c, String filter) {
        String lower = filter.toLowerCase();
        for (Segment s : c.segments) {
            if (s.incomingSink != null
                    && s.incomingSink.channel != null
                    && s.incomingSink.channel.toLowerCase().contains(lower)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Selects up to {@code maxChains} chains — at most one per distinct root entrypoint,
     * keeping the longest (deepest) chain for each root. Root groups are ordered by first
     * appearance in {@code candidates}.
     */
    List<Chain> selectDiverse(List<Chain> candidates, int maxChains) {
        if (candidates.isEmpty() || maxChains <= 0) return List.of();
        LinkedHashMap<String, Chain> longestPerRoot = new LinkedHashMap<>();
        for (Chain c : candidates) {
            String rootId = rootEntrypointId(c);
            Chain existing = longestPerRoot.get(rootId);
            if (existing == null || c.segments.size() > existing.segments.size()) {
                longestPerRoot.put(rootId, c);
            }
        }
        List<Chain> result = new ArrayList<>(Math.min(maxChains, longestPerRoot.size()));
        for (Chain c : longestPerRoot.values()) {
            if (result.size() >= maxChains) break;
            result.add(c);
        }
        return result;
    }

    private String rootEntrypointId(Chain c) {
        if (c.segments.isEmpty()) return "";
        Segment seg = c.segments.getFirst();
        if (seg.entrypoint != null && seg.entrypoint.id != null) return seg.entrypoint.id.serialize();
        DataFlowPath root = seg.path;
        if (root.entrypointId != null) {
            return root.entrypointId.serialize();
        } else {
            return root.id.serialize();
        }
    }

    private String diagnosticFromGraph(GraphQuery graph) {
        GraphQuery.PipelineDiagnostic d = graph.pipelineDiagnostic();
        return "No pipeline chains:\n"
                + "- data-flow path(s): " + d.totalPaths() + "\n"
                + "- path(s) with linked sinks: " + d.linkedPaths() + "\n"
                + "- messaging sink(s): " + d.messagingSinks() + "\n"
                + "- unresolved messaging destination(s): " + d.unresolvedMessaging() + "\n"
                + "- consumer topic(s): " + d.consumerTopics() + "\n"
                + "- persistence write sink(s): " + d.persistenceWrites() + "\n"
                + "- persistence read sink(s): " + d.persistenceReads() + "\n"
                + "Re-index after improving topic/property resolution or repository handoff metadata.";
    }
}
