package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A client of one packaged server process, which runs in a directory that contains nothing else. Servers
 * started with the same directory share their cache.
 */
final class PackagedServer implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path temp;
    final Process process;
    private final BufferedReader replies;
    private final OutputStream requests;
    private int id;
    String escapeMethod;

    PackagedServer(Path temp) throws IOException {
        this(temp, "2025-11-25");
    }

    /**
     * Starts a server.
     *
     * @param temp directory for everything the server writes
     * @param protocol MCP version the client asks for
     */
    PackagedServer(Path temp, String protocol) throws IOException {
        this.temp = temp;
        Files.createDirectories(temp.resolve("files"));
        Files.createDirectories(temp.resolve("run"));
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + temp.resolve("files"),
                "-jar",
                System.getProperty("archlens.jar"));
        builder.directory(temp.resolve("run").toFile());
        builder.environment().put("ARCHLENS_CACHE_DIR", temp.resolve("cache").toString());
        builder.redirectError(temp.resolve("stderr.log").toFile());
        process = builder.start();
        replies = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        requests = process.getOutputStream();
        request(
                "initialize",
                Map.of(
                        "protocolVersion",
                        protocol,
                        "capabilities",
                        Map.of(),
                        "clientInfo",
                        Map.of("name", "test", "version", "1")));
        send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized", "params", Map.of()));
    }

    /** Indexes and returns the structured result. */
    JsonNode run(Path project) throws IOException {
        return tool("index_workspace", Map.of("paths", List.of(project.toString())))
                .path("structuredContent");
    }

    /** Starts indexing with progress and returns the request's id without waiting. */
    int start(Path project) throws IOException {
        Map<String, Object> params = Map.of(
                "name",
                "index_workspace",
                "arguments",
                Map.of("paths", List.of(project.toString())),
                "_meta",
                Map.of("progressToken", "index"));
        send(Map.of("jsonrpc", "2.0", "id", ++id, "method", "tools/call", "params", params));
        return id;
    }

    void cancel(int request) throws IOException {
        send(Map.of(
                "jsonrpc",
                "2.0",
                "method",
                "notifications/cancelled",
                "params",
                Map.of("requestId", request, "reason", "test")));
    }

    /** Waits for a progress message and returns its progress. */
    double awaitProgress(String message) throws IOException {
        while (true) {
            JsonNode received = JSON.readTree(replies.readLine());
            assertThat(received.path("method").asString()).isEqualTo("notifications/progress");
            JsonNode progress = received.path("params");
            assertThat(progress.path("progressToken").asString()).isEqualTo("index");
            if (progress.path("message").asString().startsWith(message)) {
                return progress.path("progress").asDouble();
            }
        }
    }

    String index(Path project) throws IOException {
        return index(List.of(), project);
    }

    String index(List<String> classpath, Path project) throws IOException {
        JsonNode result = tool("index_workspace", Map.of("paths", List.of(project.toString()), "classpath", classpath));
        String text = result.path("content").get(0).path("text").asString();
        assertThat(result.path("isError").asBoolean()).as(text).isFalse();
        return text;
    }

    List<String> components() throws IOException {
        List<String> found = new ArrayList<>();
        tool("find_components", Map.of())
                .path("structuredContent")
                .path("components")
                .forEach(node -> found.add(node.path("id").asString() + ":" + property(node, "sourceLine")));
        return found.stream().sorted().toList();
    }

    List<String> mains() throws IOException {
        List<String> found = new ArrayList<>();
        tool("find_entrypoints", Map.of("type", "MAIN_METHOD"))
                .path("structuredContent")
                .path("entrypoints")
                .forEach(node -> found.add(property(node, "componentId") + ":" + property(node, "sourceLine") + " "
                        + node.path("properties").path("primary").asBoolean(false)));
        return found.stream().sorted().toList();
    }

    List<String> roles() throws IOException {
        List<String> found = new ArrayList<>();
        tool("find_components", Map.of())
                .path("structuredContent")
                .path("components")
                .forEach(node -> found.add(node.path("id").asString() + " " + property(node, "type")));
        return found.stream().sorted().toList();
    }

    /** Lists the calls without packages, which makes both languages' names for common types agree. */
    List<String> calls() throws IOException {
        List<String> found = new ArrayList<>();
        tool("query_architecture_graph", Map.of("action", "find_edges", "label", "CALLS"))
                .path("structuredContent")
                .path("edges")
                .forEach(edge -> {
                    String resolution = property(edge, "resolution");
                    found.add(method(edge, "from") + " -> " + method(edge, "to")
                            + ("resolved".equals(resolution) ? "" : " " + resolution));
                });
        return found.stream().sorted().toList();
    }

    static String method(JsonNode edge, String end) {
        String callable = property(edge, end + "Callable");
        return (callable.isEmpty() ? edge.path(end + "Id").asString() + "#" + property(edge, end + "Method") : callable)
                .replaceAll("^.*\\|", "")
                .replaceAll("[a-z]+\\.(?=[A-Za-z])(?!kt)", "");
    }

    String entrypoint() throws IOException {
        return tool("find_entrypoints", Map.of("type", "MAIN_METHOD"))
                .path("structuredContent")
                .path("entrypoints")
                .get(0)
                .path("id")
                .asString();
    }

    String dependencies(String component) throws IOException {
        return tool("get_component_dependencies", Map.of("componentId", component))
                .toString();
    }

    static String property(JsonNode node, String name) {
        return node.path("properties").path(name).asString();
    }

    List<Long> workers() {
        try (Stream<ProcessHandle> children = process.toHandle().descendants()) {
            return children.map(ProcessHandle::pid).toList();
        }
    }

    JsonNode tool(String name, Map<String, Object> arguments) throws IOException {
        return request("tools/call", Map.of("name", name, "arguments", arguments));
    }

    JsonNode request(String method, Map<String, Object> params) throws IOException {
        send(Map.of("jsonrpc", "2.0", "id", ++id, "method", method, "params", params));
        return reply();
    }

    /** Reads the reply to the last request; progress may come before it. */
    JsonNode reply() throws IOException {
        while (true) {
            String line = replies.readLine();
            assertThat(line)
                    .as(() -> "No reply; see " + temp.resolve("stderr.log"))
                    .isNotNull();
            JsonNode received = JSON.readTree(line);
            if (received.has("method")) continue;
            assertThat(received.path("id").asInt()).isEqualTo(id);
            return received.path("result");
        }
    }

    void send(Object message) throws IOException {
        String line = JSON.writeValueAsString(message);
        if (escapeMethod != null) line = line.replace(escapeMethod, escapeMethod.replace("/", "\\/"));
        requests.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        requests.flush();
    }

    /** Ends the session the way a client does. */
    @Override
    public void close() throws Exception {
        requests.close();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("The server did not exit");
        }
    }
}
