package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Code that the HiveMQ client and Compose run, without either library on the classpath. */
class PackagedFrameworkIT {
    @TempDir
    Path temp;

    private ShopProject shop;

    @BeforeEach
    void project() throws Exception {
        shop = new ShopProject(temp.resolve("shop"));
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 5})
    void receivesAndPublishesWithEachProtocol(int version) throws Exception {
        shop.service("""
                package app
                import com.hivemq.client.mqtt.MqttClient
                import com.hivemq.client.mqtt.MqttGlobalPublishFilter
                import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient
                import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish
                class Message(val topic: String)
                fun interface Listener { fun onMessage(message: Message) }
                class OrderService(private val listener: Listener, private val repo: OrderRepository) {
                    private val client: Mqtt5AsyncClient = MqttClient.builder().useMqttVersion5().buildAsync()
                    init {
                        client.publishes(MqttGlobalPublishFilter.ALL) { p -> listener.onMessage(Message(p.topic.toString())) }
                    }
                    fun place(id: String, note: String, unused: String) {
                        val message = Mqtt5Publish.builder().topic(id).payload(note.toByteArray()).build()
                        client.publish(message).whenComplete { _, _ -> repo.log(unused) }
                    }
                }
                class Archive(private val repo: OrderRepository) : Listener {
                    override fun onMessage(message: Message) = repo.save(message)
                }
                """.replace("5", "" + version));

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.entrypoints(server))
                    .containsExactly("MESSAGING_CONSUMER mqtt" + version + ".publishes", "REST_ENDPOINT /orders/{id}");
            assertThat(shop.executions(server))
                    .contains(
                            "REGISTERS OrderService#<init> -> OrderService#<init>$lambda1 registered",
                            "CALLS OrderService#<init>$lambda1 -> Listener#onMessage")
                    .noneMatch(edge -> edge.startsWith("CALLS OrderService#<init> ->"));
            // The option of publishing and what follows it are apart from the message.
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> messaging OrderService.publish known",
                            "note -> messaging OrderService.publish known",
                            "p -> persistence OrderRepository.save inferred");
            assertThat(server.tool("query_architecture_graph", Map.of("action", "find_nodes", "label", "DataFlowSink"))
                            .toString())
                    .contains("com.hivemq.client.mqtt.mqtt" + version + ".Mqtt" + version + "AsyncClient");
            assertThat(shop.text(server, "call_flow")).doesNotContain("onMessage", "log");
        }
    }

    @Test
    void connectsAPublisherWithTheSubscriberOfItsTopic() throws Exception {
        shop.service("""
                package app
                import com.hivemq.client.mqtt.MqttClient
                const val PLACED = "shop/placed"
                class OrderService(private val repo: OrderRepository) {
                    private val client = MqttClient.builder().useMqttVersion5().buildAsync()
                    fun start() {
                        client.subscribeWith().topicFilter(PLACED).callback { message -> repo.save(message) }.send()
                        client.subscribeWith().topicFilter("shop/other").callback { message -> repo.drop(message.toString()) }.send()
                        Other().publish("shop/placed")
                    }
                    fun place(id: String, note: String, unused: String) {
                        client.publishWith().topic("shop/placed").payload(id.toByteArray()).send()
                    }
                }
                class Other { fun publish(text: String) {} }
                """);

        try (PackagedServer server = new PackagedServer(temp.resolve("server"))) {
            server.index(shop.root());
            assertThat(shop.entrypoints(server))
                    .containsExactly(
                            "MESSAGING_CONSUMER mqtt5.callback",
                            "MESSAGING_CONSUMER mqtt5.callback",
                            "REST_ENDPOINT /orders/{id}");
            assertThat(shop.sinks(server))
                    .containsExactly(
                            "id -> messaging OrderService.send known",
                            "message -> persistence OrderRepository.drop known",
                            "message -> persistence OrderRepository.save known");
            assertThat(server.tool(
                                    "render_pipeline",
                                    Map.of("entrypointId", "app.OrderController#place:POST:/orders/{id}"))
                            .toString())
                    .contains("shop/placed", "save")
                    .doesNotContain("shop/other", "drop");
        }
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
