package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.ids.CallableId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A call into another module is identified from that module's declarations. */
class CrossModuleIdentityTest {

    @TempDir
    Path temp;

    @Test
    void callsReachTheOverloadDeclaredInAnotherModule() throws Exception {
        write("pom.xml", """
                <project><artifactId>shop</artifactId><packaging>pom</packaging>
                <modules><module>web</module><module>core</module></modules></project>
                """);
        write("web/pom.xml", "<project><artifactId>web</artifactId></project>");
        write("core/pom.xml", "<project><artifactId>core</artifactId></project>");
        write("core/src/main/java/core/PriceService.java", """
                package core;
                public class PriceService {
                    public int price(String name) { return 1; }
                    public int price(int id) { return 2; }
                    public int price(int id, int amount) { return 3; }
                }
                """);
        write("web/src/main/java/web/PriceServer.java", """
                package web;
                import core.PriceService;
                public class PriceServer {
                    private final PriceService prices;
                    public PriceServer(PriceService prices) { this.prices = prices; }
                    public int byCount(int id) { return prices.price(id, 4); }
                    public int byName(String name) { return prices.price(name); }
                    public int unclear() { return prices.price(Unknown.value()); }
                }
                """);

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(temp.toString()));

        assertThat(target(model, "byCount"))
                .isEqualTo(CallableId.of("core", "core.PriceService", null, "price", List.of("int", "int")));
        assertThat(target(model, "byName"))
                .isEqualTo(CallableId.of("core", "core.PriceService", null, "price", List.of("java.lang.String")));
        // Two overloads take one argument and its type is unknown.
        assertThat(target(model, "unclear")).isNull();
    }

    private static CallableId target(ArchitectureModel model, String caller) {
        CallEdge edge = model.callEdges.stream()
                .filter(candidate -> caller.equals(candidate.fromMethod))
                .findFirst()
                .orElseThrow();
        assertThat(edge.toMethod).isEqualTo("price");
        return edge.toCallable;
    }

    private void write(String path, String content) throws Exception {
        Path file = temp.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void aProjectNamedTwiceIsIndexedOnce() throws Exception {
        write("pom.xml", "<project><artifactId>solo</artifactId></project>");
        write("src/main/java/solo/SoloService.java", "package solo; public class SoloService {}");

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(temp.toString(), temp + "/./"));

        assertThat(model.components).hasSize(1);
    }
}
