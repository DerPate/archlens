package dev.dominikbreu.archlens.kotlin.worker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.extractor.frontend.CallableTrait;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.Value;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How values move within a function, as {@code in: from -> to}. */
class ValuesTest {
    private static final String TYPES = """
            package app
            class Order(val id: String, var note: String)
            class Repo {
                fun save(order: Order) {}
                fun log(text: String, level: Int) {}
                fun find(id: String): Order = Order(id, "")
            }
            """;

    @TempDir
    static Path home;

    private static KotlinRuntime runtime;

    @TempDir
    Path root;

    @BeforeAll
    static void start() throws IOException {
        runtime = KotlinRuntime.create(home);
    }

    @AfterAll
    static void stop() {
        runtime.close();
    }

    @Test
    void parametersReachArgumentsThroughLocalVariables() throws Exception {
        assertThat(flows("""
                fun run(repo: Repo, order: Order, other: Order) {
                    val copy = order
                    repo.save(copy)
                    var changing = order
                    changing = other
                    repo.save(changing)
                    if (order == other) changing = order
                    repo.log("${changing.note}!", 1)
                }
                """))
                .containsExactly(
                        "run: order -> Repo.save(order)",
                        "run: other -> Repo.save(order)",
                        "run: other -> Repo.log(text)",
                        "run: order -> Repo.log(text)",
                        "run: note -> Repo.log(text)");
    }

    @Test
    void scopeFunctionsHandOnTheirObject() throws Exception {
        assertThat(flows("""
                fun run(repo: Repo, order: Order?, other: Order) {
                    order?.let { repo.save(it) }
                    order?.also { found -> repo.save(found) }?.let { repo.log(it.id, 1) }
                    with(other) { repo.log(note, 1) }
                    other.apply { repo.save(this) }.run { repo.log(id, 2) }
                    val name = other.let { it.id.trim() }
                    repo.log(name, 3)
                }
                """))
                .containsExactly(
                        "run: order -> Repo.save(order)",
                        "run: order -> Repo.save(order)",
                        "run: order -> Repo.log(text)",
                        "run: id -> Repo.log(text)",
                        "run: other -> Repo.log(text)",
                        "run: note -> Repo.log(text)",
                        "run: other -> Repo.save(order)",
                        "run: other -> Repo.log(text)",
                        "run: id -> Repo.log(text)",
                        "run: other -> Repo.log(text)",
                        "run: id -> Repo.log(text)");
    }

    @Test
    void resultsOfGenericFunctionsConsistOfWhatTheirTypesAllow() throws Exception {
        assertThat(flows("""
                class Holder {
                    val order: Order by lazy { Order("a", "") }
                    var seen: String by kotlin.properties.Delegates.observable("") { _, _, _ -> println() }
                }
                fun run(repo: Repo, order: Order, other: Order, text: String) {
                    repo.save(order.also { other.id })
                    repo.save(order.let { other })
                    repo.save(listOf(order).first { it.id == text })
                    repo.log(listOf(order).map { text }.first(), 1)
                    repo.save(mapOf(text to order).getOrDefault(text, other))
                }
                """))
                .filteredOn(flow -> flow.contains("-> Repo") || flow.startsWith("<get-"))
                .containsExactly(
                        "<get-order>: order$lambda1() -> INVOKED",
                        "<get-order>: result of a value -> RETURN",
                        "run: order -> Repo.save(order)",
                        "run: other -> Repo.save(order)",
                        "run: order -> Repo.save(order)",
                        "run: text -> Repo.log(text)",
                        "run: text -> Repo.save(order)",
                        "run: order -> Repo.save(order)",
                        "run: other -> Repo.save(order)");
    }

    @Test
    void resultsReceiversAndReturnsKeepTheirCall() throws Exception {
        assertThat(flows("""
                fun Order.describe(prefix: String): String = prefix + note
                fun run(repo: Repo, id: String, order: Order): Order {
                    val found = repo.find(id)
                    repo.log(order.describe("x"), 0)
                    if (id.isEmpty()) return order
                    return found
                }
                """))
                .containsExactly(
                        "describe: prefix -> RETURN",
                        "describe: this -> RETURN",
                        "describe: note -> RETURN",
                        "run: id -> Repo.find(id)",
                        "run: 'x' -> A.kt.describe(prefix)",
                        "run: order -> A.kt.describe.this",
                        "run: result of A.kt.describe -> Repo.log(text)",
                        "run: order -> RETURN",
                        "run: result of Repo.find -> RETURN");
    }

    @Test
    void codeThatRunsLaterCapturesWhatItUses() throws Exception {
        assertThat(flows("""
                fun later(block: (String) -> Unit) { block("now") }
                fun run(repo: Repo, order: Order, unused: Order) {
                    val note = order.note
                    later { text ->
                        repo.log(note, 1)
                        later { repo.save(order) }
                    }
                }
                fun apart(repo: Repo, use: (Pair<String, Int>) -> Unit) {
                    val each: (Pair<String, Int>) -> Unit = { (text, level) -> repo.log(text, level) }
                }
                """))
                .containsExactly(
                        "later: block -> INVOKED",
                        "later: 'now' -> argument #0",
                        "run: order -> run$lambda1 captures note",
                        "run: note -> run$lambda1 captures note",
                        "run$lambda1: note -> Repo.log(text)",
                        "run: order -> run$lambda1 captures order",
                        "run$lambda1: order -> run$lambda1$lambda1 captures order",
                        "run$lambda1$lambda1: order -> Repo.save(order)",
                        "run$lambda1$lambda1: result of Repo.save -> RETURN",
                        "run$lambda1: run$lambda1$lambda1() -> A.kt.later(block)",
                        "run$lambda1: result of A.kt.later -> RETURN",
                        "run: run$lambda1() -> A.kt.later(block)",
                        "apart$lambda1: (text, level) -> Repo.log(text)",
                        "apart$lambda1: (text, level) -> Repo.log(level)",
                        "apart$lambda1: result of Repo.log -> RETURN");
    }

    @Test
    void propertiesAndWhatTheyHoldAreWritten() throws Exception {
        assertThat(flows("""
                class Cell<T>(var value: T)
                class State(first: Order) {
                    private var last: Order = first
                    private val byId = HashMap<String, Order>()
                    private val lazily by lazy { Repo() }
                    val latest get() = last
                    fun put(order: Order, key: String) {
                        last = order
                        this.last = Order(key, "")
                        byId[key] = order
                        byId.put(key, order)
                        byId.clear()
                        lazily.save(last)
                    }
                }
                """))
                .containsExactly(
                        "<init>: value -> value",
                        "<init>: first -> last",
                        "lazily$lambda1: result of Repo.<init> -> RETURN",
                        "<init>: lazily$lambda1() -> kotlin.lazy(initializer)",
                        "<get-lazily>: lazily$lambda1() -> INVOKED",
                        "<get-lazily>: result of a value -> RETURN",
                        "<get-latest>: last -> RETURN",
                        "put: order -> last",
                        "put: key -> Order.<init>(id)",
                        "put: '' -> Order.<init>(note)",
                        "put: result of Order.<init> -> last",
                        "put: order -> byId",
                        "put: key -> byId",
                        "put: key -> java.util.HashMap.put(key)",
                        "put: order -> java.util.HashMap.put(value)",
                        "put: byId -> java.util.HashMap.put.this",
                        "put: byId -> java.util.HashMap.clear.this",
                        "put: last -> Repo.save(order)",
                        "put: lazily -> Repo.save.this");
    }

    @Test
    void missingLibrariesAreNamedByImportsAndWrittenTypes() throws Exception {
        ModuleFacts facts = extract("""
                package app
                import com.hivemq.client.mqtt.MqttClient
                import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.launch
                import androidx.compose.runtime.Composable
                class Link(private val scope: CoroutineScope, private val listener: (String) -> Unit) {
                    private val client: Mqtt5AsyncClient = MqttClient.builder().useMqttVersion5().buildAsync()
                    private val state = MutableStateFlow("")
                    init { client.publishes("all") { p -> listener(p.topic.toString()) } }
                    fun send(text: String) {
                        scope.launch { client.publishWith().topic("t").payload(text).send() }
                        unknown(text)
                    }
                    suspend fun watch() { state.collect { listener(it) } }
                }
                @Composable fun Screen(onClick: () -> Unit) {}
                """);

        assertThat(facts.invocations())
                .extracting(call -> call.callee().owner() + "." + call.callee().name() + " " + call.status())
                .contains(
                        "com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.publishes INFERRED",
                        "kotlinx.coroutines.launch RESOLVED",
                        "com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.publishWith INFERRED",
                        "com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.topic INFERRED",
                        "com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.send INFERRED",
                        "kotlinx.coroutines.flow.MutableStateFlow.collect INFERRED",
                        ".unknown UNRESOLVED");
        assertThat(describe(facts))
                .contains(
                        "<init>: <init>$lambda1() -> com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.publishes({})",
                        "send: text -> send$lambda1 captures text",
                        "send$lambda1: text -> com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.payload(?)",
                        "send$lambda1: 't' -> com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient.topic(?)",
                        "watch: state -> kotlinx.coroutines.flow.MutableStateFlow.collect.this");
        assertThat(facts.callables())
                .filteredOn(callable -> !callable.traits().isEmpty())
                .extracting(callable -> callable.key().name() + callable.traits())
                .containsExactlyInAnyOrder(
                        "watch[" + CallableTrait.SUSPENDING + "]", "Screen[" + CallableTrait.COMPOSABLE + "]");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Lists the flows of a file next to {@link #TYPES}. */
    private List<String> flows(String code) throws IOException {
        Files.writeString(root.resolve("Types.kt"), TYPES);
        return describe(extract("package app\n" + code)).stream()
                // The service itself being passed along is of no interest here.
                .filter(flow -> !flow.contains(": repo -> "))
                .filter(flow -> !flow.matches("(<init>|find): (id|note|''|result of Order.<init>) -> .*"))
                .toList();
    }

    private ModuleFacts extract(String code) throws IOException {
        Files.writeString(root.resolve("A.kt"), code);
        List<SourceFile> sources = Files.exists(root.resolve("Types.kt"))
                ? List.of(
                        new SourceFile(Language.KOTLIN, "A.kt", null),
                        new SourceFile(Language.KOTLIN, "Types.kt", null))
                : List.of(new SourceFile(Language.KOTLIN, "A.kt", null));
        FrontendModule module = new FrontendModule(
                "m", root.toString(), sources, List.of(), List.of(), new FrontendSettings(null, null));
        ModuleFacts facts = runtime.extract(List.of(module), () -> false).getFirst();
        assertThat(facts.failedSources()).isEmpty();
        return facts;
    }

    private static List<String> describe(ModuleFacts facts) {
        return facts.flows().stream()
                .map(flow -> flow.in().name() + ": " + describe(flow.from(), flow.in(), facts) + " -> "
                        + describe(flow.to(), flow.in(), facts))
                .toList();
    }

    private static String describe(Value value, SymbolKey in, ModuleFacts facts) {
        String callee = facts.invocations().stream()
                .filter(call -> call.in().equals(in) && call.call() == value.call())
                .map(Invocation::callee)
                .map(key -> key.owner().replaceFirst("^app\\.", "") + "." + key.name())
                .distinct()
                .collect(Collectors.joining("|"));
        return switch (value.kind()) {
            case PARAMETER -> value.name();
            case PROPERTY -> value.symbol().name();
            case LITERAL -> "'" + value.name() + "'";
            case FUNCTION -> value.symbol().name() + "()";
            case RESULT -> "result of " + (callee.isEmpty() ? "a value" : callee);
            case ARGUMENT ->
                callee.isEmpty()
                        ? "argument " + value.name()
                        : callee + "(" + (value.name() == null ? "?" : value.name()) + ")";
            case RECEIVER -> callee + ".this";
            case CAPTURE -> value.symbol().name() + " captures " + value.name();
            default -> value.kind().name();
        };
    }
}
