package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** Language versions, project layouts, library formats and clients that the packaged server works with. */
@Timeout(120)
class PackagedCompatibilityIT {
    private static final String CONTROLLER = """
            package shop;
            public class OrderController {
                private final OrderService service;
                OrderController(OrderService service) { this.service = service; }
                void place(String id) { service.place(id); }
            }
            """;
    private static final String SERVICE = """
            package shop

            class OrderService(private val repository: OrderRepository) {
                fun place(id: String) { repository.save(id) }
            }
            """;
    private static final String REPOSITORY = """
            package shop;
            public class OrderRepository { public void save(String id) {} }
            """;
    private static final List<String> CALLS = List.of(
            "OrderController#place(String) -> OrderService#place(String)",
            "OrderService#place(String) -> OrderRepository#save(String)");

    @TempDir
    Path temp;

    @Test
    void everyDeclaredLanguageVersionYieldsTheSameGraph() throws Exception {
        Map<String, List<String>> replaced = new LinkedHashMap<>();
        try (PackagedServer server = new PackagedServer(temp)) {
            for (String version :
                    List.of("1.4", "1.8", "1.9", "2.0", "2.1", "2.2", "2.3", "2.4", "2.5", "2.6", "3.0")) {
                Path app = temp.resolve("v" + version);
                write(
                        app,
                        "pom.xml",
                        pom(
                                "app",
                                "<properties><kotlin.compiler.languageVersion>" + version
                                        + "</kotlin.compiler.languageVersion></properties>"));
                sources(app, "src/main/java", "src/main/kotlin");

                JsonNode result = server.run(app);

                assertThat(result.path("status").asString()).as(version).isEqualTo("complete");
                assertThat(result.path("coverage").findValuesAsString("languageVersion"))
                        .containsExactly(version);
                assertThat(server.calls()).as(version).containsExactlyElementsOf(CALLS);
                replaced.put(
                        version,
                        server.tool("get_index_diagnostics", Map.of("category", "language-version"))
                                .path("structuredContent")
                                .path("diagnostics")
                                .findValuesAsString("severity"));
            }
        }
        replaced.values().removeIf(List::isEmpty);
        assertThat(replaced.keySet()).containsExactly("1.4", "1.8", "1.9", "2.0", "2.1", "3.0");
    }

    @Test
    void everyLayoutYieldsTheSameGraph() throws Exception {
        Path alias = temp.resolve("gradle-alias");
        write(alias, "gradle/libs.versions.toml", """
                [versions]
                kotlin = "2.4.21"
                [plugins]
                kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
                """);
        write(alias, "build.gradle.kts", "plugins { alias(libs.plugins.kotlin.jvm) }\nkotlin { jvmToolchain(21) }");
        sources(alias, "src/main/java", "src/main/kotlin");
        Path groovy = temp.resolve("gradle-groovy");
        write(groovy, "build.gradle", "plugins { id 'org.jetbrains.kotlin.jvm' version '2.4.21' }");
        sources(groovy, "src/main/java", "src/main/kotlin");
        Path maven = temp.resolve("maven");
        write(maven, "pom.xml", pom("maven", ""));
        sources(maven, "src/main/java", "src/main/kotlin");
        Path inJava = temp.resolve("kotlin-in-java-root");
        write(inJava, "pom.xml", pom("kotlin-in-java-root", ""));
        sources(inJava, "src/main/java", "src/main/java");
        Path inKotlin = temp.resolve("java-in-kotlin-root");
        write(inKotlin, "build.gradle.kts", "plugins { kotlin(\"jvm\") }");
        sources(inKotlin, "src/main/kotlin", "src/main/kotlin");
        Path standalone = temp.resolve("standalone");
        sources(standalone, "", "");
        Path gradleModules = temp.resolve("gradle-modules");
        write(gradleModules, "settings.gradle.kts", "include(\"web\", \"core\")");
        write(gradleModules, "web/build.gradle.kts", "plugins { java }");
        write(gradleModules, "core/build.gradle.kts", "plugins { kotlin(\"jvm\") }");
        write(gradleModules, "web/src/main/java/shop/OrderController.java", CONTROLLER);
        write(gradleModules, "core/src/main/kotlin/shop/OrderService.kt", SERVICE);
        write(gradleModules, "core/src/main/java/shop/OrderRepository.java", REPOSITORY);
        Path mavenModules = temp.resolve("maven-modules");
        write(
                mavenModules,
                "pom.xml",
                pom(
                        "parent",
                        "<packaging>pom</packaging><modules><module>api</module><module>data</module></modules>"));
        write(mavenModules, "api/pom.xml", pom("api", ""));
        write(mavenModules, "data/pom.xml", pom("data", ""));
        write(mavenModules, "api/src/main/java/shop/OrderController.java", CONTROLLER);
        write(mavenModules, "api/src/main/kotlin/shop/OrderService.kt", SERVICE);
        write(mavenModules, "data/src/main/java/shop/OrderRepository.java", REPOSITORY);

        try (PackagedServer server = new PackagedServer(temp)) {
            for (Path project :
                    List.of(alias, groovy, maven, inJava, inKotlin, standalone, gradleModules, mavenModules)) {
                String layout = project.getFileName().toString();
                assertThat(server.run(project).path("status").asString())
                        .as(layout)
                        .isEqualTo("complete");
                assertThat(server.calls()).as(layout).containsExactlyElementsOf(CALLS);
                assertThat(server.components()).as(layout).hasSize(3);
            }
        }
    }

    @Test
    void librariesOfEveryClassFileVersionAreRead() throws Exception {
        Path app = temp.resolve("app");
        write(app, "src/main/kotlin/p/User.kt", "package p\nclass User(private val port: lib.Port)");
        String known = "[EXTERNAL_TYPE] lib.Port";

        try (PackagedServer server = new PackagedServer(temp)) {
            for (int release : List.of(8, 11, 17, 21, 25)) {
                Path classes = library(release);
                server.index(List.of(classes.toString()), app);
                assertThat(server.dependencies("p.User"))
                        .as("directory, " + release)
                        .contains(known);
                server.index(List.of(jar(classes).toString()), app);
                assertThat(server.dependencies("p.User")).as("JAR, " + release).contains(known);
            }
            JsonNode without = server.run(app);
            assertThat(without.path("status").asString()).isEqualTo("complete");
            assertThat(server.dependencies("p.User")).doesNotContain("lib.Port");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25"})
    void olderAndCurrentClientsIndexAndQuery(String protocol) throws Exception {
        Path app = temp.resolve("app");
        sources(app, "src/main/java", "src/main/kotlin");

        try (PackagedServer server = new PackagedServer(temp, protocol)) {
            // Text and the original fields are all such a client knows.
            JsonNode result = server.tool("index_workspace", Map.of("paths", List.of(app.toString())));
            assertThat(result.path("content").get(0).path("text").asString())
                    .contains("Indexed 1 project(s).", "3 component(s)", "Workspace ID: ")
                    .doesNotContain("Warning");
            assertThat(result.path("structuredContent").path("componentCount").asInt())
                    .isEqualTo(3);
            assertThat(server.tool("find_components", Map.of())
                            .path("content")
                            .get(0)
                            .path("text")
                            .asString())
                    .contains("shop.OrderService", "shop.OrderController");
            assertThat(server.tool("render_component_dependency_diagram", Map.of("name", "OrderService"))
                            .toString())
                    .contains("OrderRepository", "flowchart");
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Path library(int release) throws IOException {
        Path source = temp.resolve("lib" + release + "/src/lib/Port.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package lib; public interface Port { default void send() {} }");
        Path classes = Files.createDirectories(temp.resolve("lib" + release + "/classes"));
        assertThat(ToolProvider.getSystemJavaCompiler()
                        .run(
                                null,
                                null,
                                null,
                                "-proc:none",
                                "-Xlint:-options",
                                "--release",
                                String.valueOf(release),
                                "-d",
                                classes.toString(),
                                source.toString()))
                .isZero();
        return classes;
    }

    private static Path jar(Path classes) throws IOException {
        Path jar = classes.resolveSibling("lib.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("lib/Port.class"));
            out.write(Files.readAllBytes(classes.resolve("lib/Port.class")));
        }
        return jar;
    }

    private static void sources(Path root, String java, String kotlin) throws IOException {
        write(root.resolve(java), "shop/OrderController.java", CONTROLLER);
        write(root.resolve(kotlin), "shop/OrderService.kt", SERVICE);
        write(root.resolve(java), "shop/OrderRepository.java", REPOSITORY);
    }

    private static String pom(String name, String rest) {
        return "<project><modelVersion>4.0.0</modelVersion><groupId>g</groupId><artifactId>" + name
                + "</artifactId><version>1</version>" + rest + "</project>";
    }

    private static void write(Path root, String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
