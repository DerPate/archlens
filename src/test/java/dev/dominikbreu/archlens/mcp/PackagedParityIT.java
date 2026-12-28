package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/** The same program in Java and in Kotlin. Kotlin may not claim anything that Java code does not get. */
class PackagedParityIT {
    @TempDir
    Path temp;

    @Test
    void kotlinCodeLeadsToNoSinkThatJavaCodeDoesNot() throws Exception {
        Path java = project("java-side", "java/app/OrderService.java", """
                package app;
                import java.util.*;
                import java.util.concurrent.*;
                import org.springframework.stereotype.Service;
                @Service
                public class OrderService {
                    private final OrderRepository repo;
                    private final ExecutorService pool;
                    private final Port port;
                    private final Single single;
                    private final Marked marked;
                    private final Map<String, String> cache = new HashMap<>();
                    public OrderService(OrderRepository repo, ExecutorService pool, Port port, Single single, Marked marked) {
                        this.repo = repo;
                        this.pool = pool;
                        this.port = port;
                        this.single = single;
                        this.marked = marked;
                    }
                    public void direct(String id) { repo.save(id); }
                    public void each(String id) { List.of(id).forEach(item -> repo.save(item)); }
                    public void pooled(String id) { pool.submit(() -> repo.save(id)); }
                    public void cached(String id) { cache.put(id, id); }
                    public void severalBehind(String id) { port.send(id); }
                    public void oneBehind(String id) { single.send(id); }
                    public void componentBehind(String id) { marked.send(id); }
                }
                interface Port { void send(String id); }
                class First implements Port {
                    private final OrderRepository repo;
                    First(OrderRepository repo) { this.repo = repo; }
                    public void send(String id) { repo.save(id); }
                }
                class Second implements Port {
                    private final OrderRepository repo;
                    Second(OrderRepository repo) { this.repo = repo; }
                    public void send(String id) { repo.log(id); }
                }
                interface Single { void send(String id); }
                class Only implements Single {
                    private final OrderRepository repo;
                    Only(OrderRepository repo) { this.repo = repo; }
                    public void send(String id) { repo.save(id); }
                }
                interface Marked { void send(String id); }
                @Service
                class Component implements Marked {
                    private final OrderRepository repo;
                    Component(OrderRepository repo) { this.repo = repo; }
                    public void send(String id) { repo.save(id); }
                }
                """);
        Path kotlin = project("kotlin-side", "kotlin/app/OrderService.kt", """
                package app
                import java.util.concurrent.ExecutorService
                import org.springframework.stereotype.Service
                @Service
                class OrderService(
                    private val repo: OrderRepository,
                    private val pool: ExecutorService,
                    private val port: Port,
                    private val single: Single,
                    private val marked: Marked,
                ) {
                    private val cache = HashMap<String, String>()
                    fun direct(id: String) { repo.save(id) }
                    fun each(id: String) { listOf(id).forEach { item -> repo.save(item) } }
                    fun pooled(id: String) { pool.submit { repo.save(id) } }
                    fun cached(id: String) { cache.put(id, id) }
                    fun severalBehind(id: String) { port.send(id) }
                    fun oneBehind(id: String) { single.send(id) }
                    fun componentBehind(id: String) { marked.send(id) }
                }
                interface Port { fun send(id: String) }
                class First(private val repo: OrderRepository) : Port {
                    override fun send(id: String) { repo.save(id) }
                }
                class Second(private val repo: OrderRepository) : Port {
                    override fun send(id: String) { repo.log(id) }
                }
                interface Single { fun send(id: String) }
                class Only(private val repo: OrderRepository) : Single {
                    override fun send(id: String) { repo.save(id) }
                }
                interface Marked { fun send(id: String) }
                @Service
                class Component(private val repo: OrderRepository) : Marked {
                    override fun send(id: String) { repo.save(id) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(java);
            List<String> expected = sinks(server);
            assertThat(expected)
                    .containsExactly(
                            "/cached: store OrderService.cache",
                            "/component: persistence OrderRepository.save",
                            "/direct: persistence OrderRepository.save",
                            "/each: persistence OrderRepository.save",
                            "/pooled: persistence OrderRepository.save");

            server.index(kotlin);
            assertThat(sinks(server)).isEqualTo(expected);
        }
    }

    @Test
    void kotlinTypesWithoutAJavaCounterpartFollowTheSameRule() throws Exception {
        Path kotlin = project("kotlin-only", "kotlin/app/OrderService.kt", """
                package app
                import org.springframework.stereotype.Component
                class OrderService(
                    private val repo: OrderRepository,
                    private val port: JavaPort,
                    private val step: Step,
                    private val base: Base,
                    private val guarded: Guarded,
                    private val rule: Rule,
                ) {
                    fun direct(id: String) { port.send(id) }
                    fun each(id: String) { step.run(id) }
                    fun pooled(id: String) { base.run(id) }
                    fun cached(id: String) { guarded.run(id) }
                    fun severalBehind(id: String) { rule.run(id) }
                    fun oneBehind(id: String) { Action { repo.save(it) }.run(id) }
                    fun componentBehind(id: String) {}
                }
                sealed interface Step {
                    fun run(id: String)
                    @Component class Save(private val repo: OrderRepository) : Step {
                        override fun run(text: String) { repo.save(text) }
                    }
                    class Forgotten(private val repo: OrderRepository) : Step {
                        override fun run(id: String) { repo.log(id) }
                    }
                }
                abstract class Base(protected val repo: OrderRepository) { abstract fun run(id: String) }
                abstract class Middle(repo: OrderRepository) : Base(repo) {
                    override fun run(id: String) { repo.drop(id) }
                }
                @Component class Last(repo: OrderRepository) : Middle(repo)
                interface Guarded { fun run(id: String) }
                @Component class Guard(inner: Inner) : Guarded by inner
                class Inner(private val repo: OrderRepository) : Guarded {
                    override fun run(id: String) { repo.save(id) }
                }
                interface Rule { fun run(id: String) }
                open class Usual { open fun run(id: String) {} }
                @Component class Strict : Usual() { override fun run(id: String) { super.run(id) } }
                @Component class Loose(private val repo: OrderRepository) : Usual(), Rule {
                    override fun run(id: String) { repo.log(id) }
                }
                fun interface Action { fun run(id: String) }
                """);
        write(kotlin, "JavaPort", "public interface JavaPort { void send(String id); }");
        write(kotlin, "JavaAdapter", """
                @org.springframework.stereotype.Component
                public class JavaAdapter implements JavaPort {
                    private final OrderRepository repo;
                    JavaAdapter(OrderRepository repo) { this.repo = repo; }
                    public void send(String text) { repo.save(text); }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(kotlin);
            assertThat(sinks(server))
                    .containsExactly(
                            "/direct: persistence OrderRepository.save",
                            "/each: persistence OrderRepository.save",
                            "/pooled: persistence OrderRepository.drop",
                            "/several: persistence OrderRepository.log");
        }
    }

    private static void write(Path project, String type, String code) throws IOException {
        Files.writeString(project.resolve("src/main/java/app/" + type + ".java"), "package app;\n" + code);
    }

    private Path project(String name, String file, String service) throws IOException {
        ShopProject shop = new ShopProject(temp.resolve(name));
        shop.write("java/app/OrderController.java", """
                package app;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class OrderController {
                    private final OrderService service;
                    OrderController(OrderService service) { this.service = service; }
                    @PostMapping("/direct") void direct(String id) { service.direct(id); }
                    @PostMapping("/each") void each(String id) { service.each(id); }
                    @PostMapping("/pooled") void pooled(String id) { service.pooled(id); }
                    @PostMapping("/cached") void cached(String id) { service.cached(id); }
                    @PostMapping("/several") void several(String id) { service.severalBehind(id); }
                    @PostMapping("/one") void one(String id) { service.oneBehind(id); }
                    @PostMapping("/component") void component(String id) { service.componentBehind(id); }
                }
                """);
        shop.write(file, service);
        return shop.root();
    }

    /** Lists the sinks each endpoint reaches. */
    private static List<String> sinks(PackagedServer server) throws IOException {
        List<String> found = new ArrayList<>();
        for (JsonNode path : server.tool("trace_data_flow", Map.of())
                .path("structuredContent")
                .path("paths")) {
            String entrypoint = path.path("entrypoint").asString();
            for (JsonNode sink : path.path("sinks")) {
                String member =
                        sink.path("fieldName").asString(sink.path("method").asString());
                found.add(entrypoint.substring(entrypoint.indexOf('/')) + ": "
                        + sink.path("kind").asString() + " " + sink.path("name").asString() + "." + member);
            }
        }
        return found.stream().distinct().sorted().toList();
    }
}
