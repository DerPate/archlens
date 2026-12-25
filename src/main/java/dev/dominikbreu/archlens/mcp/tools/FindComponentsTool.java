package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool that lists components matching optional application, type, and technology filters.
 */
public class FindComponentsTool {

    private final ModelCache cache;

    /**
     * Initializes the component finder tool with access to the model cache.
     *
     * @param cache model cache to query
     */
    public FindComponentsTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Executes the component finder tool, returning components matching the filters.
     *
     * @param args arguments containing optional appId, type, technology, and language filters
     * @return list of matching components
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            if (graph.isEmpty()) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");

            String appId = ToolArgs.getString(args, "appId");
            String typeFilter = ToolArgs.getString(args, "type");
            String techFilter = ToolArgs.getString(args, "technology");

            Map<String, String> filters = new LinkedHashMap<>();
            if (typeFilter != null) filters.put("type", typeFilter);
            if (techFilter != null) filters.put("technology", techFilter);
            String language = ToolArgs.getString(args, "language");

            List<GraphQuery.GraphNode> found = appId != null
                    ? applyFilters(graph.componentNodesOwnedByQuery(appId), typeFilter, techFilter)
                    : graph.findNodes("Component", null, filters, 0);
            List<GraphQuery.GraphNode> nodes = found.stream()
                    .filter(node -> language == null
                            || node instanceof GraphQuery.ComponentNode component
                                    && language.equalsIgnoreCase(component.language()))
                    .toList();

            if (nodes.isEmpty()) {
                return ToolResult.success("No components found matching the given criteria.", List.of());
            }

            StringBuilder sb = new StringBuilder();
            sb.append("Found ").append(nodes.size()).append(" component(s):\n\n");
            List<Map<String, Object>> structured = new ArrayList<>();
            for (GraphQuery.GraphNode node : nodes) {
                if (!(node instanceof GraphQuery.ComponentNode cn)) continue;
                sb.append("- [")
                        .append(cn.type() != null ? cn.type().name() : "?")
                        .append("] ")
                        .append(cn.name())
                        .append(" (")
                        .append(cn.technology())
                        .append(")\n");
                sb.append("  QN: ").append(cn.qualifiedName()).append("\n");
                if (cn.stereotypes() != null && !cn.stereotypes().isEmpty()) {
                    sb.append("  Stereotypes: ")
                            .append(String.join(", ", cn.stereotypes()))
                            .append("\n");
                }
                Map<String, Object> props = cn.properties();
                if (props.get("sourceFile") != null) {
                    sb.append("  Source: ")
                            .append(props.get("sourceFile"))
                            .append(":")
                            .append(props.get("sourceLine"))
                            .append(" [")
                            .append(props.get("derivedFrom"))
                            .append(", confidence=")
                            .append(props.get("confidence"))
                            .append("]\n");
                }
                sb.append("\n");
                structured.add(ToolArgs.nodeAsMap(cn));
            }
            return new ToolResult(sb.toString(), structured);
        } catch (Exception e) {
            return ToolResult.error("Error finding components: " + e.getMessage());
        }
    }

    private List<GraphQuery.GraphNode> applyFilters(
            List<GraphQuery.GraphNode> nodes, String typeFilter, String techFilter) {
        if (typeFilter == null && techFilter == null) return nodes;
        return nodes.stream()
                .filter(n -> {
                    Map<String, Object> p = n.properties();
                    if (typeFilter != null) {
                        String t = p.getOrDefault("type", "").toString();
                        if (!typeFilter.equalsIgnoreCase(t) && !t.toLowerCase().contains(typeFilter.toLowerCase()))
                            return false;
                    }
                    if (techFilter != null
                            && !techFilter.equalsIgnoreCase(
                                    p.getOrDefault("technology", "").toString())) return false;
                    return true;
                })
                .toList();
    }
}
