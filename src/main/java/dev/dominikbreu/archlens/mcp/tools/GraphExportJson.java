package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphDataProjection;
import dev.dominikbreu.archlens.cache.GraphQuery;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Shared JSON contract for graph export tools. */
final class GraphExportJson {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private GraphExportJson() {}

    /** Writes JSON that is easy to read and to search line by line. */
    static Export writeIndented(GraphQuery.GraphSnapshot snapshot, Instant generatedAt) {
        return write(snapshot, generatedAt, MAPPER.writerWithDefaultPrettyPrinter());
    }

    /** Writes JSON without line breaks, which the viewer loads faster. */
    static Export writeCompact(GraphQuery.GraphSnapshot snapshot, Instant generatedAt) {
        return write(snapshot, generatedAt, MAPPER.writer());
    }

    private static Export write(GraphQuery.GraphSnapshot snapshot, Instant generatedAt, ObjectWriter writer) {
        SnapshotJson exported = SnapshotJson.from(snapshot);
        Payload payload = new Payload(exported, GraphDataProjection.from(snapshot), generatedAt);
        return new Export(writer.writeValueAsString(payload), exported.metadata());
    }

    /** The written JSON and what the tools tell about it. */
    record Export(String json, GraphQuery.GraphSnapshotMetadata metadata) {

        ToolResult result(String title, Path output) {
            Path path = output.toAbsolutePath();
            int omitted = metadata.omitted().values().stream()
                    .mapToInt(Integer::intValue)
                    .sum();
            Map<String, Object> structured = new LinkedHashMap<>();
            structured.put("outputPath", path.toString());
            structured.put("nodeCount", metadata.includedNodeCount());
            structured.put("edgeCount", metadata.includedEdgeCount());
            structured.put("omittedNodeCount", omitted);
            String text = title + " to " + path + "\nNodes: " + metadata.includedNodeCount() + "\nEdges: "
                    + metadata.includedEdgeCount();
            if (omitted > 0) {
                text += "\nIncomplete: " + omitted + " nodes did not fit and are left out ("
                        + metadata.omitted().entrySet().stream()
                                .map(entry -> entry.getValue() + " " + entry.getKey())
                                .collect(Collectors.joining(", "))
                        + "). Export without a limit to include them.";
            }
            return new ToolResult(text, structured, false, omitted > 0);
        }
    }

    record Payload(SnapshotJson snapshot, GraphDataProjection.ViewerProjections projections, Instant generatedAt) {}

    record SnapshotJson(GraphQuery.GraphSnapshotMetadata metadata, List<NodeJson> nodes, List<EdgeJson> edges) {
        static SnapshotJson from(GraphQuery.GraphSnapshot snapshot) {
            List<GraphQuery.GraphNode> nodes = snapshot.nodes().stream()
                    .filter(node -> !GraphQuery.isInternal(node))
                    .toList();
            Set<String> nodeIds = nodes.stream()
                    .map(node -> node.id().serialize())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            List<GraphQuery.GraphEdge> edges = snapshot.edges().stream()
                    .filter(GraphExportJson::isPublicSnapshotEdge)
                    .filter(edge -> nodeIds.contains(edge.fromId().serialize())
                            && nodeIds.contains(edge.toId().serialize()))
                    .toList();
            return new SnapshotJson(
                    publicMetadata(snapshot.metadata(), nodes, edges),
                    nodes.stream().map(NodeJson::from).toList(),
                    edges.stream().map(EdgeJson::from).toList());
        }
    }

    private static boolean isPublicSnapshotEdge(GraphQuery.GraphEdge edge) {
        return switch (edge.label()) {
            case "CONTAINS", "HAS_SEGMENT", "HAS_STEP", "STARTED_BY", "VISITS" -> false;
            default -> true;
        };
    }

    private static GraphQuery.GraphSnapshotMetadata publicMetadata(
            GraphQuery.GraphSnapshotMetadata raw, List<GraphQuery.GraphNode> nodes, List<GraphQuery.GraphEdge> edges) {
        return new GraphQuery.GraphSnapshotMetadata(
                raw.nodeCount(),
                raw.edgeCount(),
                nodes.size(),
                edges.size(),
                raw.truncated(),
                nodes.stream()
                        .collect(Collectors.groupingBy(
                                GraphQuery.GraphNode::label,
                                java.util.TreeMap::new,
                                Collectors.summingInt(ignoredNode -> 1))),
                edges.stream()
                        .collect(Collectors.groupingBy(
                                GraphQuery.GraphEdge::label,
                                java.util.TreeMap::new,
                                Collectors.summingInt(ignoredEdge -> 1))),
                raw.omitted());
    }

    record NodeJson(String id, String label, String name, Map<String, Object> properties) {
        static NodeJson from(GraphQuery.GraphNode node) {
            return new NodeJson(node.id().serialize(), node.label(), node.name(), node.properties());
        }
    }

    record EdgeJson(String fromId, String toId, String label, Map<String, Object> properties) {
        static EdgeJson from(GraphQuery.GraphEdge edge) {
            return new EdgeJson(edge.fromId().serialize(), edge.toId().serialize(), edge.label(), edge.properties());
        }
    }
}
