package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.renderer.EmbeddedGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The JAR contains the viewer that {@code viewer/} builds, not the stand-in of the unit tests. */
class PackagedViewerIT {
    @TempDir
    Path temp;

    @Test
    void theExportedPageContainsViewerAndGraphAndLoadsNothing() throws Exception {
        Path project = Files.createDirectories(temp.resolve("shop"));
        Files.writeString(project.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>shop</groupId><artifactId>shop</artifactId><version>1</version>
                </project>
                """);
        Path sources = Files.createDirectories(project.resolve("src/main/java/shop"));
        Files.writeString(
                sources.resolve("Checkout.java"),
                "package shop; public class Checkout { public static void main(String[] args) {} }");

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(project);
            Path page = project.resolve("viewer.html");
            server.tool("export_graph_viewer", Map.of("outputPath", page.toString()));

            assertThat(Files.readString(page))
                    .contains("<script type=\"module\">", "<style>", "cytoscape")
                    .doesNotContainPattern("<(script|link)[^>]*(src|href)=");
            assertThat(EmbeddedGraph.read(Files.readString(page))).contains("shop.Checkout");
        }
    }
}
