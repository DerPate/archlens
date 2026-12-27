package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When code runs that is handed on: at once, in a coroutine, for a stream's values or perhaps never. */
class PackagedExecutionIT {
    @TempDir
    Path temp;

    private ShopProject shop;

    @BeforeEach
    void project() throws Exception {
        shop = new ShopProject(temp.resolve("shop"));
    }

    @Test
    void launchedAndRegisteredCodeStaysApartFromDirectCalls() throws Exception {
        shop.service("""
                package app
                import com.acme.Bus
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.Dispatchers
                import kotlinx.coroutines.launch
                import kotlinx.coroutines.withContext
                data class Order(val id: String)
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope, private val bus: Bus) {
                    fun place(id: String, note: String, unused: String) {
                        repo.save(Order(id))
                        scope.launch { store(note) }
                        bus.subscribe { repo.drop(unused) }
                    }
                    private suspend fun store(text: String) = withContext(Dispatchers.IO) { repo.log(text) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .containsExactlyInAnyOrder(
                            "CALLS OrderController#place -> OrderService#place",
                            "CALLS OrderService#place -> Order#<init>",
                            "CALLS OrderService#place -> OrderRepository#save",
                            "CALLS OrderService#place -> OrderService#place$lambda1 launched",
                            "CALLS OrderService#place$lambda1 -> OrderService#store suspending",
                            "CALLS OrderService#store -> OrderService#store$lambda1 suspending",
                            "CALLS OrderService#store$lambda1 -> OrderRepository#log",
                            "REGISTERS OrderService#place -> OrderService#place$lambda2 registered",
                            "CALLS OrderService#place$lambda2 -> OrderRepository#drop");
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.save known",
                            "note -> persistence OrderRepository.log known");
            // The same holds for every view.
            String flow = shop.text(server, "call_flow");
            assertThat(flow).contains("save", "log (launched)").doesNotContain("drop", "save (launched)");
            assertThat(shop.text(server, "detect_use_cases"))
                    .contains("save", "log")
                    .doesNotContain("drop");
        }
    }

    @Test
    void functionsOfTheWorkspaceRunWhatTheyAreGiven() throws Exception {
        shop.service("""
                package app
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.launch
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope) {
                    private var kept: (String) -> Unit = {}
                    fun place(id: String, note: String, unused: String) {
                        twice(id) { found -> repo.save(found) }
                        background { repo.log(note) }
                        keep { repo.drop(unused) }
                        twice(unused, ::check)
                    }
                    private fun twice(value: String, block: (String) -> Unit) { block(value); again(value, block) }
                    private fun again(value: String, block: (String) -> Unit) = block(value)
                    private fun background(block: () -> Unit) { scope.launch { block() } }
                    private fun keep(block: (String) -> Unit) { kept = block }
                    private fun check(text: String) = repo.find(text)
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS OrderService#place -> OrderService#place$lambda1",
                            "CALLS OrderService#place -> OrderService#place$lambda2 launched",
                            "CALLS OrderService#place -> OrderService#check")
                    .noneMatch(edge -> edge.contains("-> OrderService#place$lambda3"));
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.save known",
                            "note -> persistence OrderRepository.log known",
                            "unused -> persistence OrderRepository.find known");
        }
    }

    @Test
    void aFlowRunsForItsCollectorButStateRunsItsCollectorsLater() throws Exception {
        shop.service("""
                package app
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.flow.Flow
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.asStateFlow
                import kotlinx.coroutines.flow.flow
                import kotlinx.coroutines.flow.map
                import kotlinx.coroutines.launch
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope) {
                    private val _state = MutableStateFlow("")
                    val state = _state.asStateFlow()
                    init { scope.launch { state.collect { text -> repo.log(text) } } }
                    suspend fun place(id: String, note: String, unused: String) {
                        load(id).map { it + "!" }.collect { repo.save(it) }
                        _state.value = note
                    }
                    private fun load(id: String): Flow<String> = flow { emit(repo.find(id)) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS OrderService#place -> OrderService#load$lambda1 suspending",
                            "CALLS OrderService#place -> OrderService#place$lambda2 suspending",
                            "REGISTERS OrderService#load -> OrderService#load$lambda1 deferred",
                            "REGISTERS OrderService#<init>$lambda1 -> OrderService#<init>$lambda1$lambda1 collected");
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.find known",
                            "id -> persistence OrderRepository.save known",
                            "note -> store OrderService._state known",
                            "text -> persistence OrderRepository.log known");
            assertThat(shop.entrypoints(server)).contains("STREAM_COLLECTOR state");
            // Placing an order only changes the state. The collector is linked to that, not called.
            assertThat(shop.text(server, "call_flow")).contains("save").doesNotContain("log");
            assertThat(server.tool("render_pipeline", Map.of()).toString()).contains("_state", "log");
        }
    }

    @Test
    void lazyFunctionsOnlyRunForAnOperationThatNeedsTheirResult() throws Exception {
        shop.service("""
                package app
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.CoroutineStart
                import kotlinx.coroutines.launch
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope) {
                    fun place(id: String, note: String, unused: String) {
                        val ids = listOf(id)
                        ids.asSequence().map { repo.find(it) }.toList()
                        ids.stream().peek { repo.save(it) }.forEach { repo.log(it) }
                    }
                    fun kept(ids: List<String>) = ids.asSequence().onEach { repo.drop(it) }
                    fun peeked(ids: java.util.ArrayList<String>) = ids.stream().peek { repo.drop(it) }
                    fun generated() = generateSequence { repo.find("") }
                    fun compared() = compareBy<String> { repo.find(it) }
                    fun started() = scope.launch(start = CoroutineStart.LAZY) { repo.drop("") }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS OrderService#place -> OrderService#place$lambda1",
                            "CALLS OrderService#place -> OrderService#place$lambda2",
                            "CALLS OrderService#place -> OrderService#place$lambda3",
                            "REGISTERS OrderService#kept -> OrderService#kept$lambda1 deferred",
                            "REGISTERS OrderService#peeked -> OrderService#peeked$lambda1 deferred",
                            "REGISTERS OrderService#generated -> OrderService#generated$lambda1 deferred",
                            "REGISTERS OrderService#compared -> OrderService#compared$lambda1 deferred",
                            "REGISTERS OrderService#started -> OrderService#started$lambda1 deferred");
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.find known",
                            "id -> persistence OrderRepository.log known",
                            "id -> persistence OrderRepository.save known");
        }
    }

    @Test
    void starImportsOfMissingLibrariesTellTheSameAsSingleOnes() throws Exception {
        shop.service("""
                package app
                import kotlinx.coroutines.*
                import kotlinx.coroutines.flow.*
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope) {
                    private val state = MutableStateFlow("")
                    init { scope.launch { state.collect { text -> repo.log(text) } } }
                    fun place(id: String, note: String, unused: String) {
                        scope.launch { repo.save(id) }
                        state.value = note
                    }
                }
                """);
        shop.write("kotlin/app/Screen.kt", """
                package app
                import androidx.compose.foundation.layout.*
                import androidx.compose.material3.*
                import androidx.compose.runtime.*
                import androidx.compose.ui.window.*
                class Screen(private val repo: OrderRepository) {
                    fun show() = application { Column { Button(onClick = { repo.drop("x") }) { Text("Drop") } } }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS OrderService#place -> OrderService#place$lambda1 launched",
                            "REGISTERS OrderService#<init>$lambda1 -> OrderService#<init>$lambda1$lambda1 collected");
            assertThat(shop.entrypoints(server))
                    .containsExactly(
                            "REST_ENDPOINT /orders/{id}",
                            "STREAM_COLLECTOR state",
                            "UI_EVENT Button.onClick",
                            "UI_ROOT application");
        }
    }
}
