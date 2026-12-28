package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Calls on the result of another call, such as {@code orders.findOpen().stream()}. */
class ChainedCallReceiverTest {

    @TempDir
    Path temp;

    /** The first type of the project that has a method of the same name must not be taken instead. */
    @Test
    void theyBelongToTheTypeThatIsKnownToBeCalled() throws Exception {
        Files.writeString(temp.resolve("pom.xml"), """
                <project><groupId>g</groupId><artifactId>shop</artifactId><version>1</version></project>
                """);
        Path sources = Files.createDirectories(temp.resolve("src/main/java/shop"));
        Files.writeString(sources.resolve("Shop.java"), """
                package shop;
                import java.util.List;
                interface Appointments { List<String> findOpen(); List<String> findAll(); }
                interface Base { List<String> findAll(); }
                interface Orders extends Base { List<String> findOpen(); }
                class Service {
                    private final Orders orders;
                    Service(Orders orders) { this.orders = orders; }
                    Object own() { return orders.findOpen().stream(); }
                    Object inherited() { return orders.findAll().stream(); }
                }
                """);

        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(temp.toString()));

        assertThat(model.callEdges)
                .filteredOn(edge -> "stream".equals(edge.toMethod))
                .extracting(edge -> edge.fromMethod + " " + edge.toComponentId.qualifiedName())
                .containsExactlyInAnyOrder("own shop.Orders", "inherited shop.Orders");
    }
}
