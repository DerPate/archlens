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
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Kotlin indexing through the packaged server, run from a directory that contains nothing else. */
@Timeout(120)
class PackagedKotlinIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path temp;

    private Path files;

    @BeforeEach
    void createDirectories() throws IOException {
        files = Files.createDirectories(temp.resolve("files"));
        Files.createDirectories(temp.resolve("run"));
    }

    @Test
    void declarationsAndMainsSurviveARestart() throws Exception {
        Path shop = temp.resolve("shop");
        write(shop, "build.gradle.kts", """
                plugins { kotlin("jvm") }
                compose.desktop { application { mainClass = "app.MainKt" } }
                tasks.register<JavaExec>("load") { mainClass.set("app.LoadKt") }
                """);
        write(shop, "src/main/kotlin/app/Main.kt", """
                package app

                class Pricing {
                    companion object { fun create() = Pricing() }
                }

                fun main() { Pricing.create() }
                """);
        write(shop, "src/main/kotlin/app/Load.kt", "package app\nfun main(args: Array<String>) {}");
        write(shop, "src/test/kotlin/app/MainTest.kt", "package app\nclass MainTest\nfun main() {}");

        String indexed;
        try (Server server = new Server()) {
            indexed = server.index(shop);
            assertThat(server.components()).containsExactly("app.Load.kt:1", "app.Main.kt:1", "app.Pricing:3");
        }
        assertThat(indexed).doesNotContain("Warning");
        // The worker's private copy goes with the server.
        assertThat(files).isEmptyDirectory();

        try (Server restarted = new Server()) {
            assertThat(restarted.components()).containsExactly("app.Load.kt:1", "app.Main.kt:1", "app.Pricing:3");
            assertThat(restarted.mains()).containsExactly("app.Load.kt:2 false", "app.Main.kt:7 true");
            // Queries do not need the compiler.
            assertThat(restarted.workers()).isEmpty();
        }
    }

    @Test
    void oneWorkerServesChangingWorkspacesWithoutMixingThem() throws Exception {
        Path a = temp.resolve("a");
        write(a, "src/main/kotlin/p/Service.kt", "package p\nclass Service\nclass OnlyInA");
        write(a, "src/main/kotlin/p/Removed.kt", "package p\nclass Removed");
        Path b = temp.resolve("b");
        write(b, "src/main/kotlin/p/Service.kt", "package p\n\n\nclass Service(val store: Store)");
        write(b, "src/main/java/p/Store.java", "package p; public class Store {}");
        write(b, "src/main/java/p/Caller.java", "package p; class Caller { Service service; }");
        Path java = temp.resolve("java");
        write(java, "src/main/java/p/Service.java", "package p; class Service {}");

        try (Server server = new Server()) {
            server.index(a);
            assertThat(server.components()).containsExactly("p.OnlyInA:3", "p.Removed:2", "p.Service:2");
            List<Long> worker = server.workers();
            assertThat(worker).hasSize(1);

            server.index(b);
            assertThat(server.components()).containsExactly("p.Caller:1", "p.Service:4", "p.Store:1");
            assertThat(server.dependencies("p.Caller")).contains("p.Service");

            server.index(java);
            assertThat(server.components()).containsExactly("p.Service:1");

            Files.delete(a.resolve("src/main/kotlin/p/Removed.kt"));
            write(a, "src/main/kotlin/p/Service.kt", "package p\n\nclass Service\nclass New");
            server.index(a);
            assertThat(server.components()).containsExactly("p.New:4", "p.Service:3");
            assertThat(server.workers()).isEqualTo(worker);
        }
    }

    @Test
    void aJavaOnlyServerNeverStartsAWorker() throws Exception {
        Path java = temp.resolve("java");
        write(java, "build.gradle.kts", "plugins { java }");
        write(java, "src/main/java/p/Service.java", "package p; class Service {}");
        write(java, "src/test/kotlin/p/ServiceTest.kt", "package p\nclass ServiceTest");

        try (Server server = new Server()) {
            server.index(java);
            assertThat(server.components()).containsExactly("p.Service:1");
            assertThat(server.workers()).isEmpty();
            assertThat(files).isEmptyDirectory();
        }
    }

    @Test
    void aSuppliedLibraryAppliesToItsOwnRunOnly() throws Exception {
        Path library = library();
        Path app = temp.resolve("app");
        // The compiler accepts this main only if it knows what the library's function returns.
        write(app, "src/main/kotlin/p/Main.kt", "package p\nimport lib.Lib\nfun main() = Lib.nothing()");
        write(app, "src/main/kotlin/p/Main2.kt", "package p2\nfun main() = Unit");

        try (Server server = new Server()) {
            server.index(app);
            assertThat(server.mains()).containsExactly("p2.Main2.kt:2 false");
            server.index(List.of(library.toString()), app);
            assertThat(server.mains()).containsExactly("p.Main.kt:3 false", "p2.Main2.kt:2 false");
            server.index(app);
            assertThat(server.mains()).containsExactly("p2.Main2.kt:2 false");
        }
    }

    @Test
    void aMissingLibraryCostsOnlyItsOwnTypes() throws Exception {
        Path source = temp.resolve("coroutines/kotlinx/coroutines/CoroutineScope.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package kotlinx.coroutines; public interface CoroutineScope {}");
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()))
                .isZero();
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/ConnectionManager.kt", "package p\nclass ConnectionManager");
        write(app, "src/main/kotlin/p/SubscriptionManager.kt", """
                package p

                import kotlinx.coroutines.CoroutineScope

                class SubscriptionManager(
                    private val connections: ConnectionManager,
                    private val scope: CoroutineScope,
                ) {
                    companion object { val NONE: SubscriptionManager? = null }
                }
                """);

        try (Server server = new Server()) {
            server.index(app);
            assertThat(server.dependencies("p.SubscriptionManager"))
                    .contains("ConnectionManager")
                    .doesNotContain("CoroutineScope");
            server.index(List.of(temp.resolve("coroutines").toString()), app);
            assertThat(server.dependencies("p.SubscriptionManager"))
                    .contains("ConnectionManager", "[EXTERNAL_TYPE] kotlinx.coroutines.CoroutineScope");
            assertThat(server.components()).containsExactly("p.ConnectionManager:2", "p.SubscriptionManager:5");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"equivalent-java", "equivalent-kotlin", "equivalent-mixed"})
    void equivalentApplicationsHaveTheSameRolesAndCalls(String project) throws Exception {
        try (Server server = new Server()) {
            server.index(Path.of("src/test/resources/testprojects", project).toAbsolutePath());
        }
        try (Server restarted = new Server()) {
            assertThat(restarted.roles())
                    .containsExactly(
                            "com.example.NotificationClient HTTP_CLIENT",
                            "com.example.OrderController UNKNOWN",
                            "com.example.OrderRepository REPOSITORY",
                            "com.example.OrderService SERVICE");
            assertThat(restarted.calls())
                    .filteredOn(call -> !call.contains("<init>") && !call.contains("#main("))
                    .containsExactly(
                            "OrderController#place(String) -> OrderService#place(String)",
                            "OrderService#place(String) -> NotificationClient#send(String)",
                            "OrderService#place(String) -> OrderRepository#save(String)");
            assertThat(restarted
                            .tool(
                                    "query_architecture_graph",
                                    Map.of(
                                            "action",
                                            "paths",
                                            "fromId",
                                            "com.example.OrderController",
                                            "toId",
                                            "com.example.OrderRepository"))
                            .toString())
                    .contains("CALLS");
        }
    }

    @Test
    void aFlowCrossesBothLanguagesTwice() throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/java/p/Launcher.java", """
                package p;
                public class Launcher {
                    public static void main(String[] args) { Orders.begin(args[0]); }
                }
                """);
        write(app, "src/main/kotlin/p/Start.kt", """
                @file:JvmName("Orders")
                package p

                fun start(item: String) { begin(item) }
                @JvmName("begin") fun begin(item: String, urgent: Boolean = false) = Unit
                @JvmOverloads fun begin(item: CharSequence, times: Int = 1) {
                    val store = item.toStore()
                    store.save(item.toString())
                    store.owner
                }
                private fun CharSequence.toStore() = OrderStore(length)
                """);
        write(app, "src/main/java/p/OrderStore.java", """
                package p;
                public class OrderStore {
                    public OrderStore(int size) {}
                    public void save(String item) {}
                    public void save(Object item) {}
                    public String getOwner() { return ""; }
                }
                """);

        try (Server server = new Server()) {
            server.index(app);
        }
        try (Server restarted = new Server()) {
            assertThat(restarted.calls())
                    .contains(
                            "Launcher#main(String[]) -> Start.kt#begin(CharSequence,Int)",
                            "Start.kt#begin(CharSequence,Int) -> OrderStore#save(String)",
                            "Start.kt#begin(CharSequence,Int) -> OrderStore#getOwner()",
                            "Start.kt#(CharSequence).toStore() -> OrderStore#<init>(int)");
            String diagram = restarted
                    .tool("call_flow", Map.of("entrypointId", restarted.entrypoint()))
                    .toString();
            assertThat(diagram)
                    .containsSubsequence("Launcher->>+Start_kt: begin", "Start_kt->>+OrderStore: ")
                    .contains("OrderStore: save", "OrderStore: getOwner");
        }
    }

    @Test
    void nothingUncertainBecomesAConfirmedPath() throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/Work.kt", """
                package p

                import com.missing.Bus

                class Audit { fun note(text: String) {}; fun note(number: Int) {}; fun later() {} }
                interface Port { fun send() }
                class Mail : Port { override fun send() {} }
                class Work(private val audit: Audit, private val port: Port, private val bus: Bus) {
                    fun run() {
                        bus.subscribe { audit.later() }
                        audit.note(bus.next())
                        port.send()
                    }
                }
                """);

        try (Server server = new Server()) {
            server.index(app);
            assertThat(server.calls())
                    .containsExactly(
                            "Port#send() -> Mail#send() inferred",
                            "Work#run$lambda1() -> Audit#later()",
                            "Work#run() -> Port#send()");
        }
    }

    @Test
    void aKilledWorkerIsReplaced() throws Exception {
        Path a = temp.resolve("a");
        write(a, "src/main/kotlin/p/A.kt", "package p\nclass A");

        try (Server server = new Server()) {
            server.index(a);
            ProcessHandle worker = ProcessHandle.of(server.workers().getFirst()).orElseThrow();
            worker.destroyForcibly();
            worker.onExit().get(10, TimeUnit.SECONDS);

            assertThat(server.index(a)).doesNotContain("Warning");
            assertThat(server.components()).containsExactly("p.A:2");
            assertThat(server.workers()).hasSize(1).doesNotContain(worker.pid());
        }
    }

    @Test
    void aKilledServerLeavesNeitherProcessNorFiles() throws Exception {
        Path a = temp.resolve("a");
        write(a, "src/main/kotlin/p/A.kt", "package p\nclass A");

        try (Server server = new Server()) {
            server.index(a);
            ProcessHandle worker = ProcessHandle.of(server.workers().getFirst()).orElseThrow();
            assertThat(files).isNotEmptyDirectory();

            server.process.destroyForcibly();

            worker.onExit().get(15, TimeUnit.SECONDS);
            assertThat(files).isEmptyDirectory();
        }
    }

    private Path library() throws IOException {
        Path source = temp.resolve("lib/lib/Lib.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package lib; public class Lib { public static void nothing() {} }");
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()))
                .isZero();
        return temp.resolve("lib");
    }

    private static void write(Path root, String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** A client of one packaged server process. */
    private final class Server implements AutoCloseable {
        private final Process process;
        private final BufferedReader replies;
        private final OutputStream requests;
        private int id;

        private Server() throws IOException {
            ProcessBuilder builder = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djava.io.tmpdir=" + files,
                    "-jar",
                    System.getProperty("archlens.jar"));
            builder.directory(temp.resolve("run").toFile());
            builder.environment()
                    .put("ARCHLENS_CACHE_DIR", temp.resolve("cache").toString());
            builder.redirectError(temp.resolve("stderr.log").toFile());
            process = builder.start();
            replies = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            requests = process.getOutputStream();
            request(
                    "initialize",
                    Map.of(
                            "protocolVersion",
                            "2025-11-25",
                            "capabilities",
                            Map.of(),
                            "clientInfo",
                            Map.of("name", "test", "version", "1")));
            send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized", "params", Map.of()));
        }

        private String index(Path project) throws IOException {
            return index(List.of(), project);
        }

        private String index(List<String> classpath, Path project) throws IOException {
            JsonNode result =
                    tool("index_workspace", Map.of("paths", List.of(project.toString()), "classpath", classpath));
            String text = result.path("content").get(0).path("text").asString();
            assertThat(result.path("isError").asBoolean()).as(text).isFalse();
            return text;
        }

        private List<String> components() throws IOException {
            List<String> found = new ArrayList<>();
            tool("find_components", Map.of())
                    .path("structuredContent")
                    .path("components")
                    .forEach(node -> found.add(node.path("id").asString() + ":" + property(node, "sourceLine")));
            return found.stream().sorted().toList();
        }

        private List<String> mains() throws IOException {
            List<String> found = new ArrayList<>();
            tool("find_entrypoints", Map.of("type", "MAIN_METHOD"))
                    .path("structuredContent")
                    .path("entrypoints")
                    .forEach(node -> found.add(property(node, "componentId") + ":" + property(node, "sourceLine") + " "
                            + node.path("properties").path("primary").asBoolean(false)));
            return found.stream().sorted().toList();
        }

        private List<String> roles() throws IOException {
            List<String> found = new ArrayList<>();
            tool("find_components", Map.of())
                    .path("structuredContent")
                    .path("components")
                    .forEach(node -> found.add(node.path("id").asString() + " " + property(node, "type")));
            return found.stream().sorted().toList();
        }

        /** Lists the calls without packages, which makes both languages' names for common types agree. */
        private List<String> calls() throws IOException {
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

        private static String method(JsonNode edge, String end) {
            String callable = property(edge, end + "Callable");
            return (callable.isEmpty()
                            ? edge.path(end + "Id").asString() + "#" + property(edge, end + "Method")
                            : callable)
                    .replaceAll("^.*\\|", "")
                    .replaceAll("[a-z]+\\.(?=[A-Za-z])(?!kt)", "");
        }

        private String entrypoint() throws IOException {
            return tool("find_entrypoints", Map.of("type", "MAIN_METHOD"))
                    .path("structuredContent")
                    .path("entrypoints")
                    .get(0)
                    .path("id")
                    .asString();
        }

        private String dependencies(String component) throws IOException {
            return tool("get_component_dependencies", Map.of("componentId", component))
                    .toString();
        }

        private static String property(JsonNode node, String name) {
            return node.path("properties").path(name).asString();
        }

        private List<Long> workers() {
            try (Stream<ProcessHandle> children = process.toHandle().descendants()) {
                return children.map(ProcessHandle::pid).toList();
            }
        }

        private JsonNode tool(String name, Map<String, Object> arguments) throws IOException {
            return request("tools/call", Map.of("name", name, "arguments", arguments));
        }

        private JsonNode request(String method, Map<String, Object> params) throws IOException {
            send(Map.of("jsonrpc", "2.0", "id", ++id, "method", method, "params", params));
            String reply = replies.readLine();
            assertThat(reply)
                    .as(() -> "No reply; see " + temp.resolve("stderr.log"))
                    .isNotNull();
            return JSON.readTree(reply).path("result");
        }

        private void send(Object message) throws IOException {
            requests.write((JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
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
}
