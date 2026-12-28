package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.RuntimeFlow;
import dev.dominikbreu.archlens.model.TransactionPolicy;
import dev.dominikbreu.archlens.model.ids.CallableId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Overloads with different callees stay apart in extraction, traversal and the reloaded graph. */
class OverloadIdentityTest {
    private static final String PRICING = "com.example.PricingService";
    private static final CallableId BY_NAME =
            CallableId.of("shop", PRICING, null, "price", List.of("java.lang.String"));
    private static final CallableId BY_ID = CallableId.of("shop", PRICING, null, "price", List.of("int"));

    @TempDir
    Path temp;

    private ArchitectureModel model;

    @BeforeEach
    void extract() throws Exception {
        Path root = temp.resolve("shop");
        write(root, "pom.xml", "<project><artifactId>shop</artifactId></project>");
        write(root, "src/main/java/com/example/PricingService.java", """
                package com.example;
                public class PricingService {
                    private final NameClient names = new NameClient();
                    private final StockClient stock = new StockClient();
                    public int price(String name) {
                        return names.lookup(name);
                    }
                    public int price(int id) {
                        return stock.count(id);
                    }
                    public int fallback(String name) {
                        return price(name);
                    }
                    public int price(long id) {
                        return price("x" + id);
                    }
                }
                """);
        write(root, "src/main/java/com/example/NameClient.java", """
                package com.example;
                public class NameClient {
                    public int lookup(String name) { return name.length(); }
                }
                """);
        write(root, "src/main/java/com/example/StockClient.java", """
                package com.example;
                public class StockClient {
                    public int count(int id) { return id; }
                }
                """);
        write(root, "src/main/java/com/example/NameServer.java", """
                package com.example;
                public class NameServer {
                    private final PricingService pricing = new PricingService();
                    public int first(String name) { return pricing.price(name); }
                    public int twice(String name) {
                        int one = pricing.price(name);
                        return one + pricing.price(name);
                    }
                    public int byId(int id) { return pricing.price(id); }
                }
                """);
        write(root, "src/main/java/com/example/Launcher.java", """
                package com.example;
                public class Launcher {
                    public static void main(String[] args) {
                        PricingService pricing = new PricingService();
                        pricing.price(args[0]);
                    }
                    public void main(int id) {
                        StockClient stock = new StockClient();
                        stock.count(id);
                    }
                }
                """);
        model = new ArchitectureExtractor().extract(List.of(root.toString()));
    }

    @Test
    void callsNameTheOverloadAndKeepTheReadableName() {
        assertThat(callers(BY_NAME)).containsExactlyInAnyOrder("first", "twice", "fallback", "price", "main");
        assertThat(callers(BY_ID)).containsExactly("byId");
        assertThat(model.callEdges)
                .filteredOn(edge -> BY_NAME.equals(edge.toCallable))
                .allSatisfy(edge -> assertThat(edge.toMethod).isEqualTo("price"));
    }

    @Test
    void theBodyOfOneOverloadIsNotAttributedToAnother() {
        assertThat(model.callEdges)
                .filteredOn(edge -> BY_NAME.equals(edge.fromCallable))
                .extracting(edge -> edge.toMethod)
                .containsExactly("lookup");
        assertThat(model.callEdges)
                .filteredOn(edge -> BY_ID.equals(edge.fromCallable))
                .extracting(edge -> edge.toMethod)
                .containsExactly("count");
    }

    @Test
    void separateCallSitesOfOneTargetRemainSeparateEvidence() {
        CallEdge twice = model.callEdges.stream()
                .filter(edge -> "twice".equals(edge.fromMethod))
                .reduce((_, _) -> {
                    throw new AssertionError("one relationship expected");
                })
                .orElseThrow();

        assertThat(twice.source.line).isEqualTo(6);
        assertThat(twice.callSiteLines).containsExactly(6, 7);
    }

    @Test
    void traversalFollowsTheCalledOverloadOnly() {
        RuntimeFlow flow = model.runtimeFlows.stream()
                .filter(candidate -> candidate.id.contains("Launcher"))
                .findFirst()
                .orElseThrow();

        assertThat(model.entrypoints)
                .filteredOn(entrypoint -> "main".equals(entrypoint.name))
                .extracting(entrypoint -> entrypoint.callable)
                .containsExactly(
                        CallableId.of("shop", "com.example.Launcher", null, "main", List.of("java.lang.String[]")));
        // price(int) and main(int) use StockClient, but the program runs price(String) and main(String[]).
        assertThat(flow.edges)
                .extracting(edge -> edge.toId.serialize())
                .containsExactly(PRICING, "com.example.NameClient");
    }

    @Test
    void callerQueriesDistinguishOverloadsBeforeAndAfterReload() throws Exception {
        ModelCache cache = new ModelCache(temp.resolve("cache").toString());
        cache.store(model);

        for (GraphQuery graph : List.of(cache.graph(), new ModelCache(cache.getCacheDir()).graph())) {
            assertThat(methods(graph.callersOf(BY_NAME)))
                    .containsExactlyInAnyOrder("first", "twice", "fallback", "price", "main");
            assertThat(methods(graph.callersOf(BY_ID))).containsExactly("byId");
            assertThat(graph.calleesOf(BY_ID))
                    .singleElement()
                    .satisfies(edge -> assertThat(edge.toId().serialize()).isEqualTo("com.example.StockClient"));
            assertThat(graph.callables(ComponentId.of(PRICING), "price")).contains(BY_NAME, BY_ID);

            // The established simple-name query still finds every overload.
            assertThat(methods(graph.findEdges("CALLS", Map.of("toMethod", "price"), 25)))
                    .contains("first", "byId");
            assertThat(methods(graph.findEdges("CALLS", Map.of("toCallable", "price(int)"), 25)))
                    .containsExactly("byId");
        }
    }

    private List<String> callers(CallableId target) {
        return model.callEdges.stream()
                .filter(edge -> target.equals(edge.toCallable))
                .map(edge -> edge.fromMethod)
                .toList();
    }

    private static List<String> methods(List<GraphQuery.GraphEdge> edges) {
        return edges.stream()
                .map(edge -> String.valueOf(edge.properties().get("fromMethod")))
                .toList();
    }

    private static void write(Path root, String path, String content) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void aSelfCallOfOneOverloadDoesNotQualifyTheTransactionOfAnother() {
        TransactionPolicy called = policy(BY_NAME);
        TransactionPolicy other = policy(BY_ID);
        model.transactionPolicies.addAll(List.of(called, other));

        new TransactionPolicyPostProcessor().apply(model);

        assertThat(called.limitations).containsExactly("spring-self-invocation-may-bypass-proxy");
        assertThat(other.limitations).isEmpty();
    }

    private static TransactionPolicy policy(CallableId method) {
        TransactionPolicy policy = new TransactionPolicy();
        policy.framework = "spring";
        policy.componentId = ComponentId.of(PRICING);
        policy.methodName = "price";
        policy.callable = method;
        return policy;
    }
}
