package dev.dominikbreu.archlens.mcp.tools;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.renderer.MermaidDependencySliceRenderer;
import java.util.Map;

/**
 * MCP tool that renders a focused Mermaid dependency slice for one component.
 */
public class RenderComponentDependencyDiagramTool {

    private final ModelCache cache;
    private final MermaidDependencySliceRenderer renderer = new MermaidDependencySliceRenderer();

    /**
     * Creates the tool with the shared model cache.
     *
     * @param cache model cache used by prior indexing
     */
    public RenderComponentDependencyDiagramTool(ModelCache cache) {
        this.cache = cache;
    }

    /**
     * Executes dependency diagram rendering.
     *
     * @param args JSON arguments including componentId or name, depth and includeExternalTypes
     * @return Mermaid diagram text (or an error message), plus a {diagramType} marker
     */
    public ToolResult execute(Map<String, Object> args) {
        try {
            GraphQuery graph = cache.graph();
            if (!graph.isIndexed()) return ToolResult.error("No workspace indexed yet. Call index_workspace first.");

            String ref = ToolArgs.getString(args, "componentId");
            if (ref == null) ref = ToolArgs.getString(args, "name");
            if (ref == null) return ToolResult.error("Error: provide 'componentId' or 'name'.");

            int depth = ToolArgs.getInt(args, "depth", 2);
            return new ToolResult(
                    renderer.render(graph, ref, depth, ToolArgs.getBool(args, "includeExternalTypes", false)),
                    Map.of("diagramType", "mermaid"));
        } catch (Exception e) {
            return ToolResult.error("Error rendering dependency diagram: " + e.getMessage());
        }
    }
}
