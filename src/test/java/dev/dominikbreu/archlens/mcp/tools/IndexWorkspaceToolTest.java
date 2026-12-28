package dev.dominikbreu.archlens.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.extractor.ArchitectureExtractor;
import dev.dominikbreu.archlens.extractor.IndexRun;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexWorkspaceToolTest {

    @Test
    void aFailedIndexKeepsThePreviousWorkspace(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.toString());
        cache.store(model("previous-workspace", "PreviousService"));

        IndexWorkspaceTool tool = new IndexWorkspaceTool(new FailingExtractor(), cache);

        ToolResult result =
                tool.execute(Map.of("paths", List.of(tempDir.resolve("next").toString())));

        assertThat(result.text()).contains("Error indexing workspace: boom");
        assertThat(result.error()).isTrue();
        assertThat(cache.graph().findNodes("Component", "PreviousService", Map.of(), 10))
                .hasSize(1);
        assertThat(new ModelCache(tempDir.toString()).graph().isIndexed()).isTrue();
    }

    @Test
    void successfulIndexStoresNewActiveWorkspace(@TempDir Path tempDir) throws Exception {
        IndexWorkspaceTool tool = new IndexWorkspaceTool(
                new FixedExtractor(model("next-workspace", "NextService")), new ModelCache(tempDir.toString()));

        String result =
                tool.execute(Map.of("paths", List.of(tempDir.toString()))).text();

        assertThat(result).contains("Indexed 1 project(s).");
        assertThat(new ModelCache(tempDir.toString()).graph().findNodes("Component", "NextService", Map.of(), 10))
                .extracting(n -> n.id().serialize())
                .containsExactly("NextService");
    }

    @Test
    void theTimeOfBuildingAndStoringTheGraphIsReported(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.toString());
        ToolResult result = new IndexWorkspaceTool(new FixedExtractor(model("ws", "Service")), cache)
                .execute(Map.of("paths", List.of(tempDir.toString())));

        assertThat(((Map<?, ?>) result.structured()).get("stageMillis"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsOnlyKeys("changes", "deployment", "graph", "storage");
        assertThat(new ModelCache(tempDir.toString())
                        .graph()
                        .report()
                        .orElseThrow()
                        .stageMillis())
                .containsOnlyKeys("changes", "deployment", "graph");
    }

    @Test
    void cancellingWhileTheGraphIsBuiltKeepsThePreviousWorkspace(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.toString());
        cache.store(model("previous-workspace", "PreviousService"));
        List<IndexRun> self = new ArrayList<>();
        IndexRun run = new IndexRun((done, _, _) -> {
            if (done == IndexRun.Stage.GRAPH.ordinal()) self.getFirst().cancel();
        });
        self.add(run);

        ToolResult result = new IndexWorkspaceTool(new FixedExtractor(model("next", "NextService")), cache)
                .execute(Map.of("paths", List.of(tempDir.toString())), run);

        assertThat(result.text()).contains("cancelled");
        assertThat(new ModelCache(tempDir.toString()).graph().findNodes("Component", null, Map.of(), 10))
                .extracting(node -> node.id().serialize())
                .containsExactly("PreviousService");
    }

    @Test
    void warningsReachTheCaller(@TempDir Path tempDir) {
        ArchitectureModel incomplete = model("ws", "Service");
        incomplete.warnings.add("2 kotlin file(s) of shop could not be analyzed: no worker");

        String result = new IndexWorkspaceTool(new FixedExtractor(incomplete), new ModelCache(tempDir.toString()))
                .execute(Map.of("paths", List.of(tempDir.toString())))
                .text();

        assertThat(result).contains("Warning: 2 kotlin file(s) of shop could not be analyzed: no worker");
    }

    @Test
    void aLibraryThatDoesNotExistIsRejected(@TempDir Path tempDir) {
        ToolResult result = new IndexWorkspaceTool(new ArchitectureExtractor(), new ModelCache(tempDir.toString()))
                .execute(Map.of(
                        "paths",
                        List.of(tempDir.toString()),
                        "classpath",
                        List.of(tempDir.resolve("gone.jar").toString())));

        assertThat(result.error()).isTrue();
        assertThat(result.text()).contains("gone.jar");
    }

    private static ArchitectureModel model(String workspacePath, String componentName) {
        ArchitectureModel model = new ArchitectureModel(workspacePath);
        Component component = new Component();
        component.id = ComponentId.of("" + componentName);
        component.name = componentName;
        component.type = ComponentType.SERVICE;
        model.components.add(component);
        return model;
    }

    private static class FixedExtractor extends ArchitectureExtractor {
        private final ArchitectureModel model;

        FixedExtractor(ArchitectureModel model) {
            this.model = model;
        }

        /**
         * Returns the prepared model.
         *
         * @param projectPaths ignored
         * @param classpath ignored
         * @param run ignored
         * @return the model
         */
        @Override
        public ArchitectureModel extract(List<String> projectPaths, List<String> classpath, IndexRun run) {
            return model;
        }
    }

    private static class FailingExtractor extends ArchitectureExtractor {
        /**
         * Fails.
         *
         * @param projectPaths ignored
         * @param classpath ignored
         * @param run ignored
         * @return never
         */
        @Override
        public ArchitectureModel extract(List<String> projectPaths, List<String> classpath, IndexRun run) {
            throw new IllegalStateException("boom");
        }
    }
}
