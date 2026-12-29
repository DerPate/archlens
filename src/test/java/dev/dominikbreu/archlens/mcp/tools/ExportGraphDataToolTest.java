package dev.dominikbreu.archlens.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExportGraphDataToolTest {

    @Test
    void returnsClearMessageWhenNoWorkspaceIndexed(@TempDir Path tempDir) {
        ExportGraphDataTool tool = new ExportGraphDataTool(new ModelCache(tempDir.toString()));

        String result = tool.execute(Map.of()).text();

        assertThat(result).isEqualTo("No workspace indexed yet. Call index_workspace first.");
    }

    @Test
    void writesGraphSnapshotJsonWithRawCounts(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.resolve("cache").toString());
        ArchitectureModel model = new ArchitectureModel("test");
        Component component = new Component();
        component.id = ComponentId.of("PaymentService");
        component.name = "PaymentService";
        component.qualifiedName = "com.example.PaymentService";
        component.type = ComponentType.SERVICE;
        model.components.add(component);
        cache.store(model);

        Path output = tempDir.resolve("graph.json");
        String result = new ExportGraphDataTool(cache)
                .execute(Map.of("outputPath", output.toString()))
                .text();

        assertThat(result).contains("Exported graph data to " + output.toAbsolutePath());
        assertThat(result).contains("Nodes: 1");
        assertThat(result).contains("Edges: 0");
        assertThat(Files.readString(output))
                .contains("\"snapshot\"")
                .contains("\"projections\"")
                .contains("\"pipelines\"")
                .contains("\"metadata\"")
                .contains("\"nodes\"")
                .contains("\"edges\"")
                .contains("\"label\" : \"Component\"")
                .contains("\"properties\"")
                .contains("\"qualifiedName\" : \"com.example.PaymentService\"")
                .contains("PaymentService");
    }

    @Test
    void tellsWhatALimitLeavesOut(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.resolve("cache").toString());
        ArchitectureModel model = new ArchitectureModel("test");
        for (String name : List.of("A", "B", "C")) {
            Component component = new Component();
            component.id = ComponentId.of(name);
            component.name = name;
            component.type = ComponentType.SERVICE;
            model.components.add(component);
        }
        cache.store(model);
        ExportGraphDataTool tool = new ExportGraphDataTool(cache);
        Path output = tempDir.resolve("graph.json");

        ToolResult cut = tool.execute(Map.of("outputPath", output.toString(), "limit", 1));
        String json = Files.readString(output);
        ToolResult all = tool.execute(Map.of("outputPath", output.toString()));

        assertThat(cut.text())
                .contains(
                        "Nodes: 1",
                        "Incomplete: 2 nodes did not fit and are left out (2 Component)",
                        "Export without a limit");
        assertThat(cut.structured().toString()).contains("omittedNodeCount=2");
        assertThat(json)
                .containsPattern("\"omitted\" : \\{\\s*\"Component\" : 2")
                .contains("\"truncated\" : true");
        assertThat(all.text()).contains("Nodes: 3").doesNotContain("Incomplete");
    }
}
