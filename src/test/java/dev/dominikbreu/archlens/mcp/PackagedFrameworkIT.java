package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Code that Compose runs, without the library on the classpath. */
class PackagedFrameworkIT {
    @TempDir
    Path temp;

    private ShopProject shop;

    @BeforeEach
    void project() throws Exception {
        shop = new ShopProject(temp.resolve("shop"));
    }

    @Test
    void theUserInterfaceRunsContentAndHandlers() throws Exception {
        shop.service("""
                package app
                import androidx.compose.foundation.clickable
                import androidx.compose.foundation.layout.Column
                import androidx.compose.material.Button
                import androidx.compose.material.TextField
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.LaunchedEffect
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.window.Window
                import androidx.compose.ui.window.application
                import kotlin.concurrent.thread
                class OrderService(private val repo: OrderRepository) {
                    fun place(id: String, note: String, unused: String) = repo.save(id)
                    fun load() = repo.find("all")
                    fun drop(id: String) = repo.drop(id)
                    fun search(text: String) = repo.log(text)
                }
                @Composable
                fun OrderList(service: OrderService, onDrop: (String) -> Unit) {
                    LaunchedEffect(Unit) { service.load() }
                    Column {
                        TextField(value = "", onValueChange = { service.search(it) })
                        Button(onClick = { onDrop("first") }) { Label("Drop") }
                    }
                }
                @Composable
                fun Label(text: String) {
                    var open = false
                    Column(Modifier.clickable { open = !open }) {}
                }
                @Composable
                fun Retry() = Button(onClick = ::again) {}
                fun again() { thread(block = ::again) }
                fun show(service: OrderService) = application {
                    Window(onCloseRequest = ::exitApplication) { OrderList(service, onDrop = { id -> service.drop(id) }) }
                }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            // Toggling a label, handing a click on or only repeating itself is not worth an entrypoint.
            assertThat(shop.entrypoints(server))
                    .containsExactly(
                            "REST_ENDPOINT /orders/{id}",
                            "UI_EVENT Button.onClick",
                            "UI_EVENT TextField.onValueChange",
                            "UI_ROOT application");
            String file = "OrderService.kt#";
            assertThat(shop.executions(server))
                    .contains(
                            "CALLS " + file + "show -> " + file + "show$lambda1 composed",
                            "CALLS " + file + "show$lambda1 -> " + file + "show$lambda1$lambda1 composed",
                            "CALLS " + file + "show$lambda1$lambda1 -> " + file + "OrderList composed",
                            "CALLS " + file + "OrderList -> " + file + "OrderList$lambda1 launched",
                            "CALLS " + file + "OrderList -> " + file + "OrderList$lambda2 composed",
                            "REGISTERS " + file + "OrderList$lambda2 -> " + file
                                    + "OrderList$lambda2$lambda1 registered",
                            "REGISTERS " + file + "show$lambda1$lambda1 -> " + file
                                    + "show$lambda1$lambda1$lambda1 registered");
            assertThat(shop.sinks(server))
                    .contains(
                            "id -> persistence OrderRepository.drop known",
                            "id -> persistence OrderRepository.save known",
                            "it -> persistence OrderRepository.log known")
                    .hasSize(3);
            assertThat(List.of(shop.reachedBy(server, "UI_ROOT"))).containsExactly("*: OrderRepository.find");
        }
    }
}
