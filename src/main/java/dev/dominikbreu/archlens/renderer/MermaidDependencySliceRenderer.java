package dev.dominikbreu.archlens.renderer;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Renders a focused Mermaid dependency diagram for one component.
 */
public class MermaidDependencySliceRenderer {

    /** Creates a new dependency-slice renderer. */
    public MermaidDependencySliceRenderer() {}

    /**
     * Renders a Mermaid dependency slice around a focus node.
     *
     * @param graph the graph to render
     * @param ref the focus component/node reference
     * @param depth how many hops to include around the focus
     * @return the Mermaid diagram source
     */
    public String render(GraphQuery graph, String ref, int depth) {
        return render(graph, ref, depth, false);
    }

    /**
     * Renders a Mermaid dependency slice around a focus node.
     *
     * @param graph the graph to render
     * @param ref the focus component/node reference
     * @param depth how many hops to include around the focus
     * @param externalTypes whether to show the library types that the components use
     * @return the Mermaid diagram source
     */
    public String render(GraphQuery graph, String ref, int depth, boolean externalTypes) {
        GraphNodeId rootId = graph.resolveComponent(ref).orElse(null);
        if (rootId == null) {
            MermaidStyle.Tracker tracker = new MermaidStyle.Tracker();
            return MermaidTemplateAdapters.flowchart(
                    "LR",
                    List.of(MermaidDocument.Statement.node(new MermaidDocument.Node(
                            "    ", "missing", "[", "Component not found: " + escape(ref), "]"))),
                    tracker);
        }

        List<GraphQuery.ComponentNode> allComponents = graph.allComponentNodes();
        Map<GraphNodeId, GraphQuery.ComponentNode> byId = new LinkedHashMap<>();
        for (GraphQuery.ComponentNode c : allComponents) byId.put(c.id(), c);

        Map<GraphNodeId, List<GraphQuery.GraphEdge>> outgoing = new HashMap<>();
        for (GraphQuery.GraphEdge dep : graph.dependencyEdges()) {
            outgoing.computeIfAbsent(dep.fromId(), k -> new ArrayList<>()).add(dep);
        }

        if (externalTypes) {
            for (GraphQuery.GraphEdge use : graph.externalTypeEdges(byId.keySet())) {
                outgoing.computeIfAbsent(use.fromId(), k -> new ArrayList<>()).add(use);
            }
        }

        Set<GraphNodeId> visibleNodes = new LinkedHashSet<>();
        Set<GraphQuery.GraphEdge> visibleEdges = new LinkedHashSet<>();
        traverseSlice(rootId, outgoing, Math.max(1, depth), visibleNodes, visibleEdges);

        List<MermaidDocument.Statement> statements = new ArrayList<>();
        MermaidStyle.Tracker tracker = new MermaidStyle.Tracker();
        appendSliceNodes(statements, graph, visibleNodes, byId, tracker);
        appendSliceEdges(statements, visibleEdges);
        return MermaidTemplateAdapters.flowchart("LR", statements, tracker);
    }

    private void traverseSlice(
            GraphNodeId root,
            Map<GraphNodeId, List<GraphQuery.GraphEdge>> outgoing,
            int maxDepth,
            Set<GraphNodeId> visibleNodes,
            Set<GraphQuery.GraphEdge> visibleEdges) {
        Set<GraphNodeId> visited = new HashSet<>();
        ArrayDeque<GraphNodeId> queue = new ArrayDeque<>();
        Map<GraphNodeId, Integer> depths = new HashMap<>();
        queue.add(root);
        depths.put(root, 0);

        while (!queue.isEmpty()) {
            GraphNodeId current = queue.poll();
            if (!visited.add(current)) continue;
            visibleNodes.add(current);

            int currentDepth = depths.getOrDefault(current, 0);
            if (currentDepth >= maxDepth) continue;

            for (GraphQuery.GraphEdge dep : outgoing.getOrDefault(current, List.of())) {
                visibleEdges.add(dep);
                visibleNodes.add(dep.toId());
                if (!visited.contains(dep.toId())) {
                    depths.put(dep.toId(), currentDepth + 1);
                    queue.add(dep.toId());
                }
            }
        }
    }

    private void appendSliceNodes(
            List<MermaidDocument.Statement> statements,
            GraphQuery graph,
            Set<GraphNodeId> visibleNodes,
            Map<GraphNodeId, GraphQuery.ComponentNode> byId,
            MermaidStyle.Tracker tracker) {
        for (GraphNodeId id : visibleNodes) {
            GraphQuery.ComponentNode c = byId.get(id);
            if (c == null && graph.node(id) instanceof GraphQuery.ExternalTypeNode type) {
                statements.add(MermaidDocument.Statement.node(tracker.node(
                        "    ", nodeId(id.value()), type.name() + "\n«library»", MermaidStyle.Role.EXTERNAL)));
                continue;
            }
            MermaidStyle.Role role = c != null ? MermaidStyle.roleFor(c.type()) : MermaidStyle.Role.COMPONENT;
            String label = c != null
                    ? c.name() + "\n«" + (c.type() != null ? c.type().name().toLowerCase(Locale.ROOT) : "component")
                            + "»"
                    : id.value();
            String sanitizedId = nodeId(id.value());
            statements.add(MermaidDocument.Statement.node(tracker.node("    ", sanitizedId, label, role)));
        }
    }

    private void appendSliceEdges(List<MermaidDocument.Statement> statements, Set<GraphQuery.GraphEdge> visibleEdges) {
        for (GraphQuery.GraphEdge dep : visibleEdges) {
            String kind = dep.properties().get("kind") instanceof String s ? s : "";
            statements.add(MermaidDocument.Statement.edge(MermaidDocument.Edge.labeled(
                    "    ",
                    nodeId(dep.fromId().value()),
                    nodeId(dep.toId().value()),
                    escape(kind),
                    MermaidStyle.isAsyncKind(kind))));
        }
    }

    private String nodeId(String input) {
        return MermaidStyle.nid(input);
    }

    private String escape(String input) {
        return Mermaid.escapeLabel(input);
    }
}
