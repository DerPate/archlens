package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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

    /** Label of the edges from code to functions that it hands to something else to run later. */
    static final String REGISTERS = "REGISTERS";

    /** Matches edges whose target is only assumed, or that only arrange for it to run at some time. */
    static GraphTraversal<Edge, Edge> uncertain() {
        return __.<Edge>start().or(__.has(RESOLUTION, P.neq("resolved")), __.hasLabel(REGISTERS));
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

    /** Writes the report and the graph. The stream stays open. */
    void writeTo(OutputStream out) throws IOException {
        if (report != null) out.write((REPORT_MARK + report + "\n").getBytes(StandardCharsets.UTF_8));
        graph.io(GraphSONIo.build(GraphSONVersion.V3_0)).writer().create().writeGraph(out, graph);
    }

    /** Replaces the content with what {@link #writeTo} wrote. */
    void readFrom(InputStream source) throws IOException {
        clear();
        InputStream in = new BufferedInputStream(source, 1 << 16);
        in.mark(1);
        if (in.read() == REPORT_MARK) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            for (int next; (next = in.read()) != '\n'; line.write(next)) {
                if (next < 0) throw new IOException("the file ends inside the report");
            }
            report = line.toString(StandardCharsets.UTF_8);
        } else {
            in.reset();
        }
        graph.io(GraphSONIo.build(GraphSONVersion.V3_0)).reader().create().readGraph(in, graph);
        g = graph.traversal();
        graph.vertices().forEachRemaining(v -> verticesById.put(GraphNodeId.of(v.id().toString()), v));
        projected = true;
    }
}
