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
            assertThat(graphFiles).containsExactly("architecture-graph.v2.graphson");
        }
    }

    @Test
    void ignoresLegacyUnversionedModelFile(@TempDir Path tempDir) throws Exception {
        ModelCache cache = new ModelCache(tempDir.toString());
        ArchitectureModel model = new ArchitectureModel();
        model.workspacePath = "ws";
        cache.store(model);

        // Simulate a pre-migration cache: rename the graph file to an unknown name.
        Path graphFile;
        try (var paths = Files.walk(tempDir)) {
            graphFile = paths.filter(p -> "architecture-graph.v2.graphson"
                            .equals(p.getFileName().toString()))
                    .findFirst()
                    .orElseThrow();
        }
        Files.move(graphFile, graphFile.resolveSibling("architecture-graph.old.graphson"));

        assertThat(new ModelCache(tempDir.toString()).graph().isIndexed()).isFalse();
    }

    /** A version 1 graph has no callable identities, so it cannot answer queries about overloads. */
    @Test
    void reportsThatAnOlderGraphMustBeReindexed(@TempDir Path tempDir) throws Exception {
        ArchitectureModel model = new ArchitectureModel();
        model.workspacePath = "ws";
        String key = new ModelCache(tempDir.toString()).store(model);
        Path directory = tempDir.resolve("workspaces").resolve(key);
        Files.move(
                directory.resolve("architecture-graph.v2.graphson"),
                directory.resolve("architecture-graph.v1.graphson"));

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
}
