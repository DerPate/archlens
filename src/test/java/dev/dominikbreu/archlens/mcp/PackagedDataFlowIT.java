package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/** Values followed from a Java endpoint through Kotlin code, as the packaged server reports them. */
class PackagedDataFlowIT {
    @TempDir
    Path temp;

    private Path project;

    @BeforeEach
    void project() throws IOException {
        project = Files.createDirectories(temp.resolve("shop"));
        Files.writeString(project.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion>
                <groupId>a</groupId><artifactId>shop</artifactId><version>1</version></project>
                """);
        write("java/app/OrderController.java", """
                package app;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class OrderController {
                    private final OrderService service;
                    OrderController(OrderService service) { this.service = service; }
                    @PostMapping("/orders/{id}")
                    void place(String id, String note, String unused) { service.place(id, note, unused); }
                }
                """);
        write("java/app/OrderRepository.java", """
                package app;
                @org.springframework.stereotype.Repository
                public class OrderRepository { public void save(Order order) {} public void log(String text) {} }
                """);
    }

    @Test
    void valuesPassThroughScopeFunctionsExtensionsAndResults() throws Exception {
        write("kotlin/app/OrderService.kt", """
                package app
                data class Order(val id: String, var note: String = "")
                fun Order.labelled(label: String): Order = copy(note = label)
                class OrderService(private val repo: OrderRepository) {
                    fun place(id: String, note: String, unused: String) {
                        val order = create(id).also { check(unused.isNotEmpty()) }
                        order.apply { this.note = "x" }.let { repo.save(it) }
                        with(repo) { log(order.labelled(note).note) }
                    }
                    private fun create(id: String) = Order(id)
                }
                """);

        assertThat(sinks())
                .containsExactly(
                        "id -> persistence OrderRepository.log known", // The order carries its id.
                        "id -> persistence OrderRepository.save known",
                        "note -> persistence OrderRepository.log known");
    }

    @Test
    void delegatesAndInterfacesLeadToTheCodeBehindThem() throws Exception {
        write("kotlin/app/OrderService.kt", """
                package app
                data class Order(val id: String)
                interface Store { fun keep(order: Order); fun note(text: String) }
                class Single(private val repo: OrderRepository) : Store {
                    override fun keep(value: Order) = repo.save(value)
                    override fun note(text: String) {}
                }
                class Guarded(store: Store) : Store by store
                class OrderService(private val repo: OrderRepository) {
                    private val store: Store by lazy { Guarded(Single(repo)) }
                    fun place(id: String, note: String, unused: String) {
                        store.keep(Order(id))
                        store.note(note)
                    }
                }
                """);

        assertThat(sinks()).containsExactly("id -> persistence OrderRepository.save inferred");
    }

    @Test
    void stateConnectsTheCodeThatChangesItWithTheCodeThatReadsIt() throws Exception {
        write("java/app/Report.java", """
                package app;
                import org.springframework.scheduling.annotation.Scheduled;
                public class Report {
                    private final OrderService service;
                    Report(OrderService service) { this.service = service; }
                    @Scheduled(fixedRate = 1000)
                    void report() { service.report(); }
                }
                """);
        write("kotlin/app/OrderService.kt", """
                package app
                data class Order(val id: String)
                class OrderService(private val repo: OrderRepository) {
                    private val orders = HashMap<String, Order>()
                    private var last = ""
                    val limit = 3
                    fun place(id: String, note: String, unused: String) {
                        orders[id] = Order(id)
                        last = note
                    }
                    fun report() {
                        orders.values.forEach { repo.save(it) }
                        repo.log(limit.toString())
                    }
                }
                """);

        assertThat(sinks())
                .containsExactlyInAnyOrder(
                        "id -> store OrderService.orders known",
                        "note -> store OrderService.last known",
                        "orders -> persistence OrderRepository.save known");
    }

    private void write(String path, String content) throws IOException {
        Path file = project.resolve("src/main").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** Lists every tracked value with the sinks it reaches, apart from what stands for a whole entrypoint. */
    private List<String> sinks() throws Exception {
        List<String> found = new ArrayList<>();
        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(project);
            JsonNode traced = server.tool("trace_data_flow", Map.of());
            for (JsonNode path : traced.path("structuredContent").path("paths")) {
                for (JsonNode sink : path.path("sinks")) {
                    if ("*".equals(path.path("trackedParam").asString())) continue;
                    found.add(path.path("trackedParam").asString() + " -> "
                            + sink.path("kind").asString() + " "
                            + sink.path("name").asString() + "."
                            + sink.path("method").asString() + " "
                            + sink.path("evidence").path("confidenceBand").asString());
                }
            }
            if (found.isEmpty()) found.add(traced.path("structuredContent").toString());
        }
        return found.stream().sorted().toList();
    }

    @Test
    @Timeout(60)
    void longChainsOfConditionalStepsAreFollowedQuickly() throws Exception {
        ShopProject shop = new ShopProject(temp.resolve("chain"));
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            steps.append("        q = if (note.length > %d) q.where(id) else q.isNull(note)%n".formatted(i));
        }
        shop.service("""
                package app
                import com.acme.Query
                class OrderService(private val repo: OrderRepository) {
                    fun place(id: String, note: String, unused: String) {
                        var q = Query.create()
                %s
                        repo.save(q)
                    }
                }
                """.formatted(steps));

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.save known",
                            "note -> persistence OrderRepository.save known");
        }
    }
}
