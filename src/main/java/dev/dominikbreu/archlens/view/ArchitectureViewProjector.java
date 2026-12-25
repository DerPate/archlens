package dev.dominikbreu.archlens.view;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;

/** Projects architecture graph data into a display-ready {@link ArchitectureViewProjection}. */
public final class ArchitectureViewProjector {

    /** Creates a projector with default settings. */
    public ArchitectureViewProjector() {}

    private static final Set<String> VIEW_RELATIONSHIPS =
            Set.of("DEPENDS_ON", "STATE_HANDOFF", "READS_STATE", "WRITES_STATE", "STARTS_AT", "STARTED_BY");

    /**
     * Projects a component view for the given scope.
     *
     * @param graph the architecture graph to project from
     * @param scopeId the application or module id to restrict the view to (blank for global)
     * @param title the title for the resulting view
     * @param maxNodes the maximum number of nodes to include
     * @return the projected component view
     */
    public ArchitectureViewProjection projectComponentView(
            GraphQuery graph, String scopeId, String title, int maxNodes) {
        return projectComponentView(graph, scopeId, title, maxNodes, false);
    }

    /**
     * Projects a component view for the given scope.
     *
     * @param graph the architecture graph to project from
     * @param scopeId the application or module id to restrict the view to (blank for global)
     * @param title the title for the resulting view
     * @param maxNodes the maximum number of components to include
     * @param externalTypes whether to add the library types that the components use
     * @return the projected component view
     */
    public ArchitectureViewProjection projectComponentView(
            GraphQuery graph, String scopeId, String title, int maxNodes, boolean externalTypes) {

        Set<String> scopeIds = resolveScope(graph, scopeId);

        List<ArchitectureViewProjection.Node> nodes =
                new ArrayList<>(graph.findNodes("Component", null, Map.of(), 0).stream()
                        .filter(node -> scopeIds.isEmpty()
                                || scopeIds.contains(node.id().serialize()))
                        .sorted(componentPriority())
                        .limit(Math.max(1, maxNodes))
                        .map(node -> new ArchitectureViewProjection.Node(
                                node.id().serialize(),
                                String.valueOf(node.properties()
                                        .getOrDefault("name", node.id().serialize())),
                                "component",
                                node.properties()))
                        .toList());

        Set<GraphNodeId> selectedIds =
                nodes.stream().map(node -> GraphNodeId.of(node.id())).collect(Collectors.toSet());

        List<ArchitectureViewProjection.Edge> edges =
                new ArrayList<>(graph.findEdgesBetween(selectedIds, VIEW_RELATIONSHIPS).stream()
                        .filter(edge -> !edge.fromId().equals(edge.toId()))
                        .map(edge -> new ArchitectureViewProjection.Edge(
                                edge.fromId().serialize(),
                                edge.toId().serialize(),
                                edge.label(),
                                relationshipTitle(edge.label(), edge.properties())))
                        .toList());
        if (externalTypes) addExternalTypes(graph, selectedIds, nodes, edges);

        List<String> warnings = new ArrayList<>();
        if (edges.isEmpty()) {
            warnings.add("No architectural edges found between the selected components");
        }

        return new ArchitectureViewProjection(ArchitectureViewKind.COMPONENT, title, scopeId, nodes, edges, warnings);
    }

    private static void addExternalTypes(
            GraphQuery graph,
            Set<GraphNodeId> components,
            List<ArchitectureViewProjection.Node> nodes,
            List<ArchitectureViewProjection.Edge> edges) {
        Set<GraphNodeId> added = new HashSet<>();
        for (GraphQuery.GraphEdge use : graph.externalTypeEdges(components)) {
            if (added.add(use.toId())) {
                GraphQuery.GraphNode type = graph.node(use.toId());
                nodes.add(new ArchitectureViewProjection.Node(
                        type.id().serialize(), type.name(), "library", type.properties()));
            }
            edges.add(new ArchitectureViewProjection.Edge(
                    use.fromId().serialize(), use.toId().serialize(), use.label(), "library type"));
        }
    }

    // Resolves component IDs belonging to this scope via OWNS edges from the app node.
    private static Set<String> resolveScope(GraphQuery graph, String scopeId) {
        if (StringUtils.isBlank(scopeId)) {
            return Set.of();
        }
        return graph.findEdges("OWNS", Map.of(), GraphQuery.MAX_RESULTS).stream()
                .filter(edge -> scopeId.equals(edge.fromId().serialize()))
                .map(edge -> edge.toId().serialize())
                .collect(Collectors.toSet());
    }

    private static Comparator<GraphQuery.GraphNode> componentPriority() {
        // Avoid chained .reversed() — it reverses the entire preceding chain each time,
        // not just the last criterion. Use Comparator.reverseOrder() or negation per criterion.
        return Comparator.<GraphQuery.GraphNode, Boolean>comparing(
                        node -> bool(node, "workflowRelevant"), Comparator.reverseOrder())
                .thenComparing(node -> bool(node, "businessRelevant"), Comparator.reverseOrder())
                .thenComparingInt(node -> -intProp(node, "workflowBridgeScore")) // high bridge score first
                .thenComparingInt(node -> intProp(node, "noiseScore")) // low noise first
                .thenComparingInt(node -> -intProp(node, "architecturalWeight")) // high weight first
                .thenComparing(node -> String.valueOf(
                        node.properties().getOrDefault("name", node.id().serialize())));
    }

    private static String relationshipTitle(String label, Map<String, Object> properties) {
        Object kind = properties.get("kind");
        if (kind != null && !kind.toString().isBlank()) {
            return kind.toString();
        }
        return label.toLowerCase().replace('_', ' ');
    }

    private static boolean bool(GraphQuery.GraphNode node, String key) {
        return Boolean.TRUE.equals(node.properties().get(key));
    }

    private static int intProp(GraphQuery.GraphNode node, String key) {
        Object value = node.properties().get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return 0;
    }
}
