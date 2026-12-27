package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When code runs that is handed on: at once, after a suspension or perhaps never. */
class PackagedExecutionIT {
    @TempDir
    Path temp;

    private ShopProject shop;

    @BeforeEach
    void project() throws Exception {
        shop = new ShopProject(temp.resolve("shop"));
    }

    @Test
    void functionsGivenToLibrariesStayApartFromDirectCalls() throws Exception {
        shop.service("""
                package app
                import com.acme.Bus
                import kotlinx.coroutines.CoroutineScope
                import kotlinx.coroutines.launch
                data class Order(val id: String)
                class OrderService(private val repo: OrderRepository, private val scope: CoroutineScope, private val bus: Bus) {
                    fun place(id: String, note: String, unused: String) {
                        repo.save(Order(id))
                        listOf(id).forEach { repo.log(it) }
                        scope.launch { store(note) }
                        bus.subscribe { repo.drop(unused) }
                        listOf(id).asSequence().onEach { repo.drop(it) }
                    }
                    private suspend fun store(text: String) = check(text)
                    private suspend fun check(text: String) { repo.find(text) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            // Only the compiler's word counts: inline functions run their lambda, any other may keep it.
            assertThat(shop.executions(server))
                    .containsExactlyInAnyOrder(
                            "CALLS OrderController#place -> OrderService#place",
                            "CALLS OrderService#place -> Order#<init>",
                            "CALLS OrderService#place -> OrderRepository#save",
                            "CALLS OrderService#place -> OrderRepository#log",
                            "REGISTERS OrderService#place -> OrderService#place$lambda2 registered",
                            "CALLS OrderService#place$lambda2 -> OrderService#store suspending",
                            "CALLS OrderService#store -> OrderService#check suspending",
                            "CALLS OrderService#check -> OrderRepository#find",
                            "REGISTERS OrderService#place -> OrderService#place$lambda3 registered",
                            "CALLS OrderService#place$lambda3 -> OrderRepository#drop",
                            "REGISTERS OrderService#place -> OrderService#place$lambda4 registered",
                            "CALLS OrderService#place$lambda4 -> OrderRepository#drop");
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.log known",
                            "id -> persistence OrderRepository.save known");
            // The same holds for every view.
            assertThat(shop.text(server, "call_flow")).contains("save", "log").doesNotContain("drop", "find");
            assertThat(shop.text(server, "detect_use_cases"))
                    .contains("save", "log")
                    .doesNotContain("drop");
        }
    }

    @Test
    void functionsOfTheWorkspaceRunWhatTheyAreGiven() throws Exception {
        shop.service("""
                package app
                class OrderService(private val repo: OrderRepository) {
                    private var kept: (String) -> Unit = {}
                    fun place(id: String, note: String, unused: String) {
                        twice(id) { found -> repo.save(found) }
                        keep { repo.drop(unused) }
                        twice(note, ::check)
                    }
                    private fun twice(value: String, block: (String) -> Unit) { block(value); again(value, block) }
                    private fun again(value: String, block: (String) -> Unit) = block(value)
                    private fun keep(block: (String) -> Unit) { kept = block }
                    private fun check(text: String) { repo.find(text) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS OrderService#place -> OrderService#place$lambda1",
                            "CALLS OrderService#place -> OrderService#check")
                    .noneMatch(edge -> edge.contains("-> OrderService#place$lambda2"));
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> persistence OrderRepository.save known",
                            "note -> persistence OrderRepository.find known");
        }
    }
}
