package dev.dominikbreu.archlens.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** A project in which a Java endpoint hands {@code id}, {@code note} and {@code unused} to a Kotlin service. */
final class ShopProject {
    private final Path root;

    ShopProject(Path root) throws IOException {
        this.root = root;
        Files.createDirectories(root);
        Files.writeString(root.resolve("pom.xml"), """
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
                public class OrderRepository {
                    public void save(Object order) {}
                    public void log(String text) {}
                    public void drop(String text) {}
                    public String find(String id) { return null; }
                }
                """);
    }

    Path root() {
        return root;
    }

    void service(String code) throws IOException {
        write("kotlin/app/OrderService.kt", code);
    }

    void write(String path, String content) throws IOException {
        Path file = root.resolve("src/main").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** Lists every tracked value with the sinks it reaches, apart from what stands for a whole entrypoint. */
    List<String> sinks(PackagedServer server) throws IOException {
        List<String> found = new ArrayList<>();
        for (JsonNode path : server.tool("trace_data_flow", Map.of())
                .path("structuredContent")
                .path("paths")) {
            String value = path.path("trackedParam").asString();
            if ("*".equals(value)) continue;
            for (JsonNode sink : path.path("sinks")) {
                found.add(value + " -> " + sink.path("kind").asString() + " "
                        + sink.path("name").asString() + "."
                        + sink.path("method").asString() + " "
                        + sink.path("evidence").path("confidenceBand").asString());
            }
        }
        return found.stream().sorted().toList();
    }

    /** Lists calls and registrations with when the called code runs. */
    List<String> executions(PackagedServer server) throws IOException {
        List<String> found = new ArrayList<>();
        for (String label : List.of("CALLS", "REGISTERS")) {
            server.tool("query_architecture_graph", Map.of("action", "find_edges", "label", label))
                    .path("structuredContent")
                    .path("edges")
                    .forEach(edge -> found.add((label + " " + name(edge, "from") + " -> " + name(edge, "to") + " "
                                    + PackagedServer.property(edge, "execution"))
                            .trim()));
        }
        return found;
    }

    private static String name(JsonNode edge, String end) {
        return PackagedServer.method(edge, end).replaceAll("\\(.*", "");
    }

    /** Lists the entrypoints with their paths. */
    List<String> entrypoints(PackagedServer server) throws IOException {
        List<String> found = new ArrayList<>();
        server.tool("find_entrypoints", Map.of())
                .path("structuredContent")
                .path("entrypoints")
                .forEach(node ->
                        found.add(PackagedServer.property(node, "type") + " " + PackagedServer.property(node, "path")));
        return found.stream().sorted().toList();
    }

    /** Lists the sinks of the entrypoints of a type, by tracked value. */
    String[] reachedBy(PackagedServer server, String type) throws IOException {
        List<String> found = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        server.tool("find_entrypoints", Map.of("type", type))
                .path("structuredContent")
                .path("entrypoints")
                .forEach(node -> ids.add(node.path("id").asString()));
        for (JsonNode path : server.tool("trace_data_flow", Map.of())
                .path("structuredContent")
                .path("paths")) {
            if (!ids.contains(path.path("entrypointId").asString())) continue;
            for (JsonNode sink : path.path("sinks")) {
                found.add(path.path("trackedParam").asString() + ": "
                        + sink.path("name").asString() + "."
                        + sink.path("method").asString());
            }
        }
        return found.stream().sorted().toArray(String[]::new);
    }

    /** Returns a tool's answer about the Java endpoint. */
    String text(PackagedServer server, String tool) throws IOException {
        return server.tool(tool, Map.of("entrypointId", "app.OrderController#place:POST:/orders/{id}"))
                .path("content")
                .get(0)
                .path("text")
                .asString();
    }
}
