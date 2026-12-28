package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP tool that traverses dependencies around a selected component.
 */
public class GetComponentDependenciesTool {

    private final ModelCache cache;

    /**
     * Initializes the component dependencies tool with access to the model cache.
     *
     * @param cache model cache to query
     */
    public GetComponentDependenciesTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Executes the component dependencies tool, returning dependencies around the specified component.
     *
     * @param args arguments containing componentId or component name
     * @return dependencies and their call paths
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            if (graph.isEmpty()) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");

            String ref = ToolArgs.getString(args, "componentId");
            if (ref == null) ref = ToolArgs.getString(args, "name");
            if (ref == null) return ToolResult.error("Error: provide 'componentId' or 'name'.");

            int depth = ToolArgs.getInt(args, "depth", 1);
            boolean condensed = ToolArgs.getBool(args, "condensed", true);

            GraphNodeId rootNodeId = graph.resolveComponent(ref).orElse(null);
            if (rootNodeId == null) return ToolResult.error("Component not found: " + ref);

            GraphQuery.GraphNode root = graph.component(ComponentId.of(rootNodeId.value()));
            if (root == null) return ToolResult.error("Component not found: " + ref);

            Set<GraphNodeId> reachable = new LinkedHashSet<>();
            reachable.add(rootNodeId);
            graph.reachable(rootNodeId, "out", "DEPENDS_ON", depth, 1000).forEach(n -> reachable.add(n.id()));

            List<GraphQuery.GraphEdge> edges = new ArrayList<>(graph.findEdges("DEPENDS_ON", Map.of(), 10_000).stream()
                    .filter(e -> reachable.contains(e.fromId())
                            && reachable.contains(e.toId())
                            && !e.fromId().equals(e.toId()))
                    .toList());
            if (ToolArgs.getBool(args, "includeExternal", true)) {
                // A library type is one step away from its user, so users at the last step do not count.
                Set<GraphNodeId> users = new LinkedHashSet<>(Set.of(rootNodeId));
                if (depth > 1) {
                    graph.reachable(rootNodeId, "out", "DEPENDS_ON", depth - 1, 1000)
                            .forEach(n -> users.add(n.id()));
                }
                edges.addAll(graph.externalTypeEdges(users));
            }

            if (edges.isEmpty()) {
                return ToolResult.success(
                        "No dependencies found for component: " + root.name() + " (depth=" + depth + ", condensed="
                                + condensed + ")",
                        List.of());
            }
            return format(edges, root, graph, depth, condensed);
        } catch (Exception e) {
            return ToolResult.error("Error getting dependencies: " + e.getMessage());
        }
    }

    private ToolResult format(
            List<GraphQuery.GraphEdge> edges,
            GraphQuery.GraphNode root,
            GraphQuery graph,
            int depth,
            boolean condensed) {
        String rootType = root instanceof GraphQuery.ComponentNode cn && cn.type() != null
                ? cn.type().name()
                : "?";
        StringBuilder sb = new StringBuilder();
        sb.append("Dependencies for [")
                .append(rootType)
                .append("] ")
                .append(root.name())
                .append(" (depth=")
                .append(depth)
                .append(", condensed=")
                .append(condensed)
                .append("):\n\n");
        List<Map<String, Object>> structured = new ArrayList<>();
        for (GraphQuery.GraphEdge edge : edges) {
            GraphQuery.GraphNode to = graph.node(edge.toId());
            if (to instanceof GraphQuery.ExternalTypeNode type) {
                sb.append("  -> [EXTERNAL_TYPE] ")
                        .append(type.qualifiedName())
                        .append(" [")
                        .append(edge.properties().get("origins"))
                        .append("]\n");
                structured.add(ToolArgs.edgeAsMap(edge));
                continue;
            }
            String toLabel = to instanceof GraphQuery.ComponentNode cn && cn.type() != null
                    ? "[" + cn.type().name() + "] " + cn.name()
                    : edge.toId().serialize();
            Map<String, Object> p = edge.properties();
            sb.append("  -> ")
                    .append(toLabel)
                    .append(" [")
                    .append(p.getOrDefault("kind", "?"))
                    .append(", ")
                    .append(p.getOrDefault("derivedFrom", "?"))
                    .append(", evidence-score=")
                    .append(p.getOrDefault("confidence", "?"))
                    .append("]\n");
            structured.add(ToolArgs.edgeAsMap(edge));
        }
        return new ToolResult(sb.toString(), structured);
    }
}
