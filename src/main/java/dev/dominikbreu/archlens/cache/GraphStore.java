package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.tinkerpop.gremlin.process.traversal.P;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversal;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.__;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.Graph;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.apache.tinkerpop.gremlin.structure.io.graphson.GraphSONIo;
import org.apache.tinkerpop.gremlin.structure.io.graphson.GraphSONVersion;
import org.apache.tinkerpop.gremlin.tinkergraph.structure.TinkerGraph;

/**
 * Owns the TinkerPop in-memory graph.
 *
 * <p>Package-private fields {@code graph}, {@code g}, and {@code verticesById} are accessed
 * directly by {@link GraphProjector} (write path) and {@link GraphQuery} (read path).
 * Nothing outside the {@code cache} package touches TinkerGraph directly.</p>
 */
class GraphStore {
    /** Edge property telling how certain a target is; edges without it are certain. */
    static final String RESOLUTION = "resolution";

    /** Matches edges whose target is only assumed. */
    static GraphTraversal<Edge, Edge> uncertain() {
        return __.<Edge>start().has(RESOLUTION, P.neq("resolved"));
    }

    Graph graph = TinkerGraph.open();
    GraphTraversalSource g = graph.traversal();
    final Map<GraphNodeId, Vertex> verticesById = new LinkedHashMap<>();
    boolean projected = false;

    /** Starts the line before the graph that holds {@link #report}. */
    private static final char REPORT_MARK = '#';
    /** How the graph came about, as JSON in one line, or {@code null}. No query can mistake it for a node. */
    String report;

    boolean isEmpty() {
        return verticesById.isEmpty();
    }

    boolean isIndexed() {
        return projected;
    }

    long vertexCount() {
        return verticesById.size();
    }

    long edgeCount() {
        return g.E().count().next();
    }

    void clear() {
        try {
            g.close();
            graph.close();
        } catch (Exception ignored) {
        }
        graph = TinkerGraph.open();
        g = graph.traversal();
        verticesById.clear();
        projected = false;
        report = null;
    }

    String serializeGraphSON() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (report != null) out.writeBytes((REPORT_MARK + report + "\n").getBytes(StandardCharsets.UTF_8));
        graph.io(GraphSONIo.build(GraphSONVersion.V3_0)).writer().create().writeGraph(out, graph);
        return out.toString(StandardCharsets.UTF_8);
    }

    void loadFrom(String graphSON) throws Exception {
        clear();
        String nodes = graphSON;
        if (!graphSON.isEmpty() && graphSON.charAt(0) == REPORT_MARK) {
            int end = graphSON.indexOf('\n');
            if (end < 0) throw new IOException("the file ends inside the report");
            report = graphSON.substring(1, end);
            nodes = graphSON.substring(end + 1);
        }
        ByteArrayInputStream in = new ByteArrayInputStream(nodes.getBytes(StandardCharsets.UTF_8));
        graph.io(GraphSONIo.build(GraphSONVersion.V3_0)).reader().create().readGraph(in, graph);
        g = graph.traversal();
        graph.vertices().forEachRemaining(v -> verticesById.put(GraphNodeId.of(v.id().toString()), v));
        projected = true;
    }

    static GraphStore deserializeGraphSON(String json) throws Exception {
        GraphStore store = new GraphStore();
        store.loadFrom(json);
        return store;
    }
}
