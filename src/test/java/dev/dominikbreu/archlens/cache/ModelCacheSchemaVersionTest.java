package dev.dominikbreu.archlens.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelCacheSchemaVersionTest {

    @Test
    void persistsUnderVersionedGraphSONFilename(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.toString());
        ArchitectureModel model = new ArchitectureModel();
        model.workspacePath = "ws";
        cache.store(model);

        try (var paths = Files.walk(tempDir)) {
            List<String> graphFiles = paths.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("architecture-graph") && n.endsWith(".graphson"))
                    .toList();
            assertThat(graphFiles).singleElement().asString().startsWith("architecture-graph.v3.");
        }
    }

    /** Older graphs lack callable identities, or could be cut off by a crash without anyone noticing. */
    @ParameterizedTest
    @ValueSource(strings = {"architecture-graph.v1.graphson", "architecture-graph.v2.graphson"})
    void reportsThatAnOlderGraphMustBeReindexed(String older, @TempDir Path tempDir) throws Exception {
        ArchitectureModel model = new ArchitectureModel();
        model.workspacePath = "ws";
        String key = new ModelCache(tempDir.toString()).store(model);
        Path directory = tempDir.resolve("workspaces").resolve(key);
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.delete(file);
        }
        Files.writeString(directory.resolve(older), "{}");

        ModelCache cache = new ModelCache(tempDir.toString());
        assertThatThrownBy(cache::graph)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("another ArchLens version")
                .hasMessageContaining("index_workspace");
        assertThatThrownBy(() -> cache.inWorkspace(key, () -> "read"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("index_workspace");

        cache.store(model);
        new ModelCache(tempDir.toString()).graph();
        assertThat(cache.inWorkspace(key, () -> "read")).contains("read");
    }

    @Test
    void aDamagedSnapshotListIsReportedAndRepairedByIndexing(@TempDir Path tempDir) throws Exception {
        ArchitectureModel model = new ArchitectureModel();
        model.workspacePath = "ws";
        String key = new ModelCache(tempDir.toString()).store(model);
        Path list = tempDir.resolve("workspaces").resolve(key).resolve("snapshots.v3.json");
        for (String damaged : List.of("{\"complete\":", "null", "{\"complete\":\"../../x\"}")) {
            Files.writeString(list, damaged);

            ModelCache cache = new ModelCache(tempDir.toString());
            assertThatThrownBy(cache::graph).isInstanceOf(IOException.class).hasMessageContaining("damaged");
            cache.store(model);
            assertThat(new ModelCache(tempDir.toString()).inWorkspace(key, () -> "read"))
                    .contains("read");
        }
    }
}
