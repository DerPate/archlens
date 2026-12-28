package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** Kotlin indexing through the packaged server, run from a directory that contains nothing else. */
@Timeout(120)
class PackagedKotlinIT {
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
        try (PackagedServer server = new PackagedServer(temp)) {
            indexed = server.index(shop);
            assertThat(server.components()).containsExactly("app.Load.kt:1", "app.Main.kt:1", "app.Pricing:3");
        }
        assertThat(indexed).doesNotContain("Warning");
        // The worker's private copy goes with the server.
        assertThat(files).isEmptyDirectory();

        try (PackagedServer restarted = new PackagedServer(temp)) {
            assertThat(restarted.components()).containsExactly("app.Load.kt:1", "app.Main.kt:1", "app.Pricing:3");
            assertThat(restarted.mains()).containsExactly("app.Load.kt:2 false", "app.Main.kt:7 true");
            // Queries do not need the compiler.
            assertThat(restarted.workers()).isEmpty();
        }
    }

    @Test
    void identicalKotlinNamesStayWithTheirProject() throws Exception {
        Path shop = temp.resolve("shop");
        Path billing = temp.resolve("billing");
        List<String> paths = List.of(shop.toString(), billing.toString());
        for (Path project : List.of(shop, billing)) {
            write(project, "build.gradle.kts", "");
            write(project, "src/main/kotlin/Main.kt", "fun main() { println(\"" + project.getFileName() + "\") }");
        }
        try (PackagedServer server = new PackagedServer(temp)) {
            JsonNode result = server.tool("index_workspace", Map.of("paths", paths, "force", true))
                    .path("structuredContent");
            assertThat(result.path("status").asString()).isEqualTo("complete");
            assertThat(result.path("appCount").asInt()).isEqualTo(2);
            assertThat(result.path("entrypointCount").asInt()).isEqualTo(2);
            assertThat(result.path("componentCount").asInt()).isEqualTo(2);
            assertOwnership(server);
            for (Path project : List.of(shop, billing)) {
                write(project, "src/main/kotlin/Main.kt", "fun main() { shared.Service().run() }");
                write(project, "src/main/kotlin/Service.kt", """
                        package shared
                        interface Port { fun run() }
                        class Service : Port { override fun run() {} }
                        fun execute(port: Port) { port.run() }
                        """);
                write(project, "src/main/java/Caller.java", """
                        package %s;
                        import shared.ServiceKt;
                        class Caller { void call() { ServiceKt.execute(new shared.Service()); } }
                        """.formatted(project.getFileName()));
            }
            for (var order : List.of(paths, paths.reversed())) {
                server.tool("index_workspace", Map.of("paths", order, "force", true));
                assertLocalCalls(server);
            }
        }
        try (PackagedServer server = new PackagedServer(temp)) {
            assertLocalCalls(server);
            assertThat(server.tool("index_workspace", Map.of("paths", paths.reversed()))
                            .path("structuredContent")
                            .path("reused")
                            .asBoolean())
                    .isTrue();
            assertLocalCalls(server);
        }
    }

    @Test
    void conflictingDeclarationsWithinOneModuleAreReported() throws Exception {
        Path shop = temp.resolve("shop");
        write(shop, "build.gradle.kts", "");
        write(shop, "src/main/kotlin/First.kt", "package shared\nclass Service");
        write(shop, "src/main/kotlin/Second.kt", "package shared\nclass Service");
        try (PackagedServer server = new PackagedServer(temp)) {
            JsonNode result = server.run(shop);
            assertThat(result.path("status").asString()).isEqualTo("partial");
            assertThat(result.path("coverage").findValue("failedFiles").asInt()).isPositive();
            assertThat(server.tool("get_index_diagnostics", Map.of("category", "identity-collision"))
                            .path("structuredContent")
                            .path("diagnostics")
                            .toString())
                    .contains("shared.Service", ".kt");
        }
    }

    private static void assertOwnership(PackagedServer server) throws IOException {
        var owns = edges(server, "OWNS");
        var starts = edges(server, "STARTS_AT");
        assertThat(starts).hasSize(2);
        for (String app : List.of("shop", "billing")) {
            String main = app + "|Main.kt";
            assertThat(owns).anySatisfy(edge -> {
                assertThat(edge.path("fromId").asString()).isEqualTo(app);
                assertThat(edge.path("toId").asString()).isEqualTo(main);
            });
            assertThat(starts).anySatisfy(edge -> {
                assertThat(edge.path("fromId").asString()).isEqualTo(main + "#main");
                assertThat(edge.path("toId").asString()).isEqualTo(main);
            });
        }
    }

    private static Collection<JsonNode> edges(PackagedServer server, String label) throws IOException {
        return server.tool("query_architecture_graph", Map.of("action", "find_edges", "label", label))
                .path("structuredContent")
                .path("edges")
                .values();
    }

    private static void assertLocalCalls(PackagedServer server) throws IOException {
        assertOwnership(server);
        var calls = edges(server, "CALLS");
        for (String app : List.of("shop", "billing")) {
            assertThat(calls).anySatisfy(edge -> {
                assertThat(edge.path("fromId").asString()).isEqualTo(app + "|Main.kt");
                assertThat(edge.path("toId").asString()).isEqualTo(app + "|shared.Service");
                assertThat(PackagedServer.property(edge, "toCallable")).isEqualTo(app + "|shared.Service#run()");
            });
            assertThat(calls).anySatisfy(edge -> {
                assertThat(edge.path("fromId").asString()).isEqualTo(app + ".Caller");
                assertThat(edge.path("toId").asString()).isEqualTo(app + "|shared.Service.kt");
                assertThat(PackagedServer.property(edge, "toCallable"))
                        .isEqualTo(app + "|shared.Service.kt#execute(shared.Port)");
            });
            assertThat(calls).anySatisfy(edge -> {
                assertThat(edge.path("fromId").asString()).isEqualTo(app + "|shared.Port");
                assertThat(edge.path("toId").asString()).isEqualTo(app + "|shared.Service");
            });
        }
        assertThat(calls).allSatisfy(edge -> {
            String owner = PackagedServer.property(edge, "fromCallable").split("\\|")[0];
            assertThat(edge.path("toId").asString()).startsWith(owner + "|");
        });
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

        try (PackagedServer server = new PackagedServer(temp)) {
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

        try (PackagedServer server = new PackagedServer(temp)) {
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

        try (PackagedServer server = new PackagedServer(temp)) {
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

        try (PackagedServer server = new PackagedServer(temp)) {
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
        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(Path.of("src/test/resources/testprojects", project).toAbsolutePath());
        }
        try (PackagedServer restarted = new PackagedServer(temp)) {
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

        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(app);
        }
        try (PackagedServer restarted = new PackagedServer(temp)) {
            assertThat(restarted.calls())
                    .contains(
                            "Launcher#main(String[]) -> Start.kt#begin(CharSequence,Int)",
                            "Start.kt#begin(CharSequence,Int) -> OrderStore#save(String)",
                            "Start.kt#begin(CharSequence,Int) -> OrderStore#getOwner()",
                            "Start.kt#(CharSequence).toStore() -> OrderStore#<init>(int)");
            // The filter selects where to start. What starts there still crosses languages.
            assertThat(restarted
                            .tool("find_entrypoints", Map.of("language", "java"))
                            .toString())
                    .contains("p.Launcher");
            assertThat(restarted
                            .tool("find_entrypoints", Map.of("language", "kotlin"))
                            .toString())
                    .doesNotContain("p.Launcher");
            assertThat(restarted
                            .tool("find_components", Map.of("language", "kotlin"))
                            .toString())
                    .contains("p.Start.kt")
                    .doesNotContain("p.OrderStore");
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

        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(app);
            assertThat(server.calls())
                    .containsExactly(
                            // Every implementation of an interface counts, as in plain Java code.
                            "Port#send() -> Mail#send()",
                            "Work#run$lambda1() -> Audit#later()",
                            "Work#run() -> Port#send()");
        }
    }

    @Test
    void aKilledWorkerIsReplaced() throws Exception {
        Path a = temp.resolve("a");
        write(a, "src/main/kotlin/p/A.kt", "package p\nclass A");

        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(a);
            ProcessHandle worker = ProcessHandle.of(server.workers().getFirst()).orElseThrow();
            worker.destroyForcibly();
            worker.onExit().get(10, TimeUnit.SECONDS);
            write(a, "src/main/kotlin/p/A.kt", "package p\nclass A // changed");

            assertThat(server.index(a)).doesNotContain("Warning");
            assertThat(server.components()).containsExactly("p.A:2");
            assertThat(server.workers()).hasSize(1).doesNotContain(worker.pid());
        }
    }

    @Test
    void aKilledServerLeavesNeitherProcessNorFiles() throws Exception {
        Path a = temp.resolve("a");
        write(a, "src/main/kotlin/p/A.kt", "package p\nclass A");

        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(a);
            ProcessHandle worker = ProcessHandle.of(server.workers().getFirst()).orElseThrow();
            assertThat(files).isNotEmptyDirectory();

            server.process.destroyForcibly();

            worker.onExit().get(15, TimeUnit.SECONDS);
            assertThat(files).isEmptyDirectory();
        }
    }

    @Test
    void readersKeepTheLatestCompleteResultAcrossRestarts() throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/A.kt", "package p\nclass A");
        write(app, "src/main/java/p/B.java", "package p; public class B {}");
        JsonNode complete;
        try (PackagedServer server = new PackagedServer(temp)) {
            complete = server.run(app);
        }
        assertThat(complete.path("status").asString()).isEqualTo("complete");
        assertThat(complete.path("activePredatesRequest").asBoolean(true)).isFalse();

        write(app, "src/main/kotlin/p/A.kt", "package p\nclass A\nclass C\nfun broken( {");
        JsonNode partial;
        try (PackagedServer server = new PackagedServer(temp)) {
            partial = server.run(app);
            assertThat(server.components()).containsExactly("p.A:2", "p.B:1");
        }
        assertThat(partial.path("status").asString()).isEqualTo("partial");
        assertThat(partial.path("activeSnapshotId")).isEqualTo(complete.path("snapshotId"));
        assertThat(partial.path("activePredatesRequest").asBoolean()).isTrue();

        write(app, "src/main/java/p/B.java", "package p; public class B { void");
        JsonNode second;
        try (PackagedServer server = new PackagedServer(temp)) {
            second = server.run(app);
        }
        try (PackagedServer restarted = new PackagedServer(temp)) {
            assertThat(restarted.components()).containsExactly("p.A:2", "p.B:1");
            String replaced = partial.path("snapshotId").asString();
            assertThat(restarted
                            .tool("find_components", Map.of("snapshotId", replaced))
                            .toString())
                    .contains("Unknown snapshotId", second.path("snapshotId").asString());
            Map<String, Object> selected =
                    Map.of("snapshotId", second.path("snapshotId").asString());
            assertThat(restarted.tool("find_components", selected).toString()).contains("p.C");
            assertThat(restarted.components()).containsExactly("p.A:2", "p.B:1");

            JsonNode report = restarted.tool("get_index_diagnostics", selected).path("structuredContent");
            assertThat(report.path("status").asString()).isEqualTo("partial");
            assertThat(report.path("versions").path("kotlin-compiler").asString())
                    .isEqualTo("2.5.0");
            assertThat(report.path("diagnostics").findValuesAsString("file"))
                    .containsExactlyInAnyOrder("src/main/kotlin/p/A.kt", "src/main/java/p/B.java");
            assertThat(report.path("snapshots").findValuesAsString("status")).containsExactly("complete", "partial");
        }

        write(app, "src/main/kotlin/p/A.kt", "package p\nclass A\nclass D(val x: missing.Library)");
        write(app, "src/main/java/p/B.java", "package p; public class B {}");
        try (PackagedServer server = new PackagedServer(temp)) {
            JsonNode last = server.run(app);
            // Something unresolved alone does not make a result partial.
            assertThat(last.path("status").asString()).isEqualTo("complete");
            assertThat(last.path("coverage").findValue("unresolved").asInt()).isPositive();
            assertThat(server.components()).containsExactly("p.A:2", "p.B:1", "p.D:3");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "tools/call", "notifications/cancelled"})
    void aCancelledRunIsNotAnsweredAndChangesNothing(String escape) throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/A.kt", "package p\nclass A");
        try (PackagedServer server = new PackagedServer(temp)) {
            server.index(app);
            write(app, "src/main/kotlin/p/A.kt", "package p\nclass Changed");
            List<Long> worker = server.workers();

            server.escapeMethod = escape.isEmpty() ? null : escape;
            int run = server.start(app);
            assertThat(server.awaitProgress("Analyzing")).isEqualTo(3);
            server.cancel(run);

            // The next reply belongs to the next request.
            assertThat(server.components()).containsExactly("p.A:2");
            server.index(app);
            assertThat(server.components()).containsExactly("p.Changed:2");
            assertThat(server.workers()).isEqualTo(worker);
        }
    }

    @Test
    void aWorkerLostMidwayCostsOnlyKotlinAndNotTheLastCompleteResult() throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/A.kt", "package p\nclass A");
        write(app, "src/main/java/p/B.java", "package p; public class B {}");
        try (PackagedServer server = new PackagedServer(temp)) {
            server.start(app);
            server.awaitProgress("Analyzing");
            // One that dies before the job is sent is replaced, so this goes on until the run is over.
            AtomicBoolean over = new AtomicBoolean();
            Thread killer = Thread.ofPlatform().start(() -> {
                while (!over.get()) {
                    server.workers().forEach(pid -> ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly));
                    Thread.onSpinWait();
                }
            });
            JsonNode lost;
            try {
                lost = server.reply().path("structuredContent");
            } finally {
                over.set(true);
                killer.join();
            }
            assertThat(lost.path("status").asString()).isEqualTo("partial");
            assertThat(server.components()).containsExactly("p.B:1");
            assertThat(server.tool("get_index_diagnostics", Map.of("language", "kotlin", "severity", "error"))
                            .toString())
                    .contains("frontend-failure");

            assertThat(server.run(app).path("status").asString()).isEqualTo("complete");
            assertThat(server.components()).containsExactly("p.A:2", "p.B:1");
            assertThat(server.workers()).hasSize(1);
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

    @Test
    void javaImportsOfWholeKotlinPackagesTellTheSameAsSingleOnes() throws Exception {
        ShopProject single =
                javaCaller("single", "import k.Svc; import k.K; import k.UtilKt; import static k.UtilKt.free;");
        ShopProject star = javaCaller("star", "import k.*; import static k.UtilKt.*;");

        try (PackagedServer server = new PackagedServer(temp.resolve("imports"))) {
            server.index(single.root());
            List<String> expected = server.calls();
            assertThat(expected)
                    .contains(
                            "Caller#go(String) -> Svc#go(String)",
                            "Caller#go(String) -> Util.kt#free()",
                            "Caller#go(String) -> Util.kt#other()")
                    .anyMatch(call -> call.startsWith("Caller#go(String) -> K#top"))
                    .anyMatch(call -> call.contains("Svc#over") && call.endsWith("inferred"));
            server.index(star.root());
            assertThat(server.calls()).isEqualTo(expected);
        }
    }

    private ShopProject javaCaller(String name, String imports) throws Exception {
        ShopProject project = new ShopProject(temp.resolve(name));
        project.service("package app\nclass OrderService { fun place(id: String, note: String, unused: String) {} }");
        project.write("kotlin/k/Util.kt", """
                package k
                object K { @JvmStatic fun top(q: String) = q }
                class Svc { fun go(id: String) {}; fun over(x: String) {}; fun over(x: Int) {} }
                fun free() {}
                fun other() {}
                """);
        project.write("java/app/Caller.java", """
                package app;
                %s
                @org.springframework.stereotype.Service
                public class Caller {
                    private final Svc svc;
                    Caller(Svc svc) { this.svc = svc; }
                    void go(String id) {
                        svc.go(id);
                        K.top("q");
                        UtilKt.other();
                        free();
                        java.util.List.of(id).forEach(x -> svc.over(x));
                    }
                }
                """.formatted(imports));
        return project;
    }
}
