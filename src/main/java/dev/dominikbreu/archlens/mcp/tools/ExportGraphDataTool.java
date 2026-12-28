package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.io.AtomicFileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

/** MCP tool that writes graph snapshot JSON for external viewers. */
public class ExportGraphDataTool {

    private static final Path DEFAULT_OUTPUT = Path.of("docs", "GRAPH_DATA.json");

    private final ModelCache cache;
    private final AtomicFileWriter atomicFileWriter = new AtomicFileWriter();

    /**
     * Creates the tool with the shared model cache.
     *
     * @param cache model cache used by prior indexing
     */
    public ExportGraphDataTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Exports graph data to the requested path.
     *
     * @param args JSON arguments including outputPath and limit
     * @return export status text plus a structured {outputPath, nodeCount, edgeCount, omittedNodeCount} summary
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            if (graph.isEmpty()) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");

            Path output = ExportTarget.resolve(args, DEFAULT_OUTPUT, graph);
            int limit = ToolArgs.getInt(args, "limit", 0);
            GraphQuery.GraphSnapshot snapshot = graph.snapshot(limit);
            GraphExportJson.Export export = GraphExportJson.writeIndented(snapshot, Instant.now());

            atomicFileWriter.write(output, export.json().getBytes(StandardCharsets.UTF_8));

            return export.result("Exported graph data", output);
        } catch (Exception e) {
            return ToolResult.error("Error exporting graph data: " + e.getMessage());
        }
    }
}
