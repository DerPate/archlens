package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.GraphQuery;
import dev.dominikbreu.archlens.cache.ModelCache;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Freezes what indexing a Java project yields: the graph and the answers of the query tools, compared
 * with reviewed files under {@code src/test/resources/baseline}.
 *
 * <p>Every project is indexed twice, from copies in different directories, and read back by a server
 * that did not index it. Temporary roots and cache ids are replaced, and unordered nodes and edges are
 * sorted; edge direction, identities, properties and source lines are compared as they are.
 *
 * <p>After an intended change run with {@code -DargLine=-Darchlens.updateBaseline=true} and review the
 * difference in version control.
 */
class JavaBaselineTest {
    private static final Path BASELINE = Path.of("src/test/resources/baseline");
    private static final Path PROJECTS = Path.of("src/test/resources/testprojects");

    /** Local build output, ignored by Git, that must not influence the expectation. */
    private static final Set<String> BUILD_OUTPUT = Set.of(".gradle", "bin", "build", "target");

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "plain-java-sample",
                "plain-java-calls-sample",
                "spring-pipeline-sample",
                "gradle-springboot-sample",
                "quarkus-sample",
                "javaee-sample",
                "multimodule-sample"
            })
    void indexingYieldsTheReviewedGraphAndAnswers(String project) throws Exception {
        Snapshot first = index(project, tempDir.resolve("first"));
        Snapshot second = index(project, tempDir.resolve("elsewhere/second"));

        assertThat(second.graph()).isEqualTo(first.graph());
        assertThat(second.answers()).isEqualTo(first.answers());
        assertMatchesBaseline(project + ".graph.txt", first.graph());
        assertMatchesBaseline(project + ".tools.txt", first.answers());
    }

    private record Snapshot(String graph, String answers) {}

    /** Indexes a copy of the project, then checks that a restarted server sees the same results. */
    private static Snapshot index(String project, Path directory) throws Exception {
        Path root = copy(PROJECTS.resolve(project), directory.resolve(project));
        String cacheDir = directory.resolve("cache").toString();

        ModelCache cache = new ModelCache(cacheDir);
        McpServer server = new McpServer(cache);
        String indexing = call(server, "index_workspace", Map.of("paths", List.of(root.toString())));
        Snapshot indexed = snapshot(server, cache, indexing, root);

        ModelCache reloaded = new ModelCache(cacheDir);
        Snapshot restarted = snapshot(new McpServer(reloaded), reloaded, indexing, root);
        assertThat(restarted.graph()).as("graph after a restart").isEqualTo(indexed.graph());
        assertThat(restarted.answers()).as("answers after a restart").isEqualTo(indexed.answers());
        return indexed;
    }

    private static Snapshot snapshot(McpServer server, ModelCache cache, String indexing, Path root) throws Exception {
        GraphQuery graph = cache.graph();
        List<String> lines = new ArrayList<>();
        for (var node : graph.findNodes(null, null, Map.of(), GraphQuery.MAX_RESULTS)) {
            lines.add("node " + node.label() + " " + node.id().serialize() + " " + stable(node.properties()));
        }
        for (var edge : graph.findEdges(null, Map.of(), GraphQuery.MAX_RESULTS)) {
            lines.add("edge " + edge.fromId().serialize() + " -" + edge.label() + "-> "
                    + edge.toId().serialize() + " " + stable(edge.properties()));
        }
        String nodesAndEdges =
                lines.stream().map(line -> normalize(line, root)).sorted().collect(Collectors.joining("\n", "", "\n"));

        StringBuilder answers = new StringBuilder(indexing);
        for (String tool : List.of("list_apps", "find_entrypoints", "find_components", "detect_use_cases")) {
            answers.append(call(server, tool, Map.of()));
        }
        answers.append(call(server, "render_pipeline", Map.of("maxChains", 50)));
        answers.append(call(server, "trace_data_flow", Map.of()));
        // The summary lists equal counts in no particular order.
        answers.append(call(server, "query_architecture_graph", Map.of("action", "summary"))
                .lines()
                .sorted()
                .collect(Collectors.joining("\n", "", "\n\n")));
        for (String component : ids(graph, "Component")) {
            answers.append(call(server, "get_component_dependencies", Map.of("componentId", component, "depth", 2)));
        }
        for (String entrypoint : ids(graph, "Entrypoint")) {
            answers.append(call(server, "call_flow", Map.of("entrypointId", entrypoint)));
        }
        return new Snapshot(nodesAndEdges, normalize(answers.toString(), root));
    }

    private static List<String> ids(GraphQuery graph, String label) {
        return graph.findNodes(label, null, Map.of(), GraphQuery.MAX_RESULTS).stream()
                .map(node -> node.id().serialize())
                .sorted()
                .toList();
    }

    /** Calls a tool as an MCP client would and renders its text and structured content. */
    private static String call(McpServer server, String tool, Map<String, Object> arguments) {
        var specification = server.buildToolSpecifications().stream()
                .filter(candidate -> tool.equals(candidate.tool().name()))
                .findFirst()
                .orElseThrow();
        var result = specification.callHandler().apply(null, new McpSchema.CallToolRequest(tool, arguments));
        String text = ((McpSchema.TextContent) result.content().getFirst()).text();
        return "=== " + tool + " " + stable(arguments) + " error=" + result.isError() + "\n" + text.stripTrailing()
                + "\n--- structured\n" + stable(result.structuredContent()) + "\n\n";
    }

    /** Renders nested values with sorted keys, so that map iteration order cannot matter. */
    private static String stable(Object value) {
        return switch (value) {
            case Map<?, ?> map -> {
                Map<String, String> sorted = new TreeMap<>();
                map.forEach((key, item) -> sorted.put(String.valueOf(key), stable(item)));
                yield sorted.toString();
            }
            case List<?> list ->
                list.stream().map(JavaBaselineTest::stable).toList().toString();
            case null, default -> String.valueOf(value);
        };
    }

    private static String normalize(String text, Path root) {
        return text.replace(root.toString(), "$ROOT")
                .replaceAll("[0-9a-f]{16}-(?=" + root.getFileName() + ")", "HASH-")
                .replaceAll("\\d{8}T\\d{6}Z-[0-9a-f]{8}", "SNAPSHOT")
                .replaceAll("durationMillis=\\d+", "durationMillis=N")
                .replaceAll("stageMillis=\\{[^}]*}", "stageMillis=N")
                .replaceAll("startedAt=[^,}]+", "startedAt=TIME")
                .replace("archlens=" + McpServer.SERVER_VERSION, "archlens=VERSION");
    }

    private static void assertMatchesBaseline(String name, String actual) throws IOException {
        Path file = BASELINE.resolve(name);
        if (Boolean.getBoolean("archlens.updateBaseline")) {
            Files.createDirectories(BASELINE);
            Files.writeString(file, actual);
        }
        assertThat(file).as("reviewed baseline").exists();
        assertThat(actual).isEqualTo(Files.readString(file));
    }

    private static Path copy(Path source, Path target) throws IOException {
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = source.relativize(file);
                if (BUILD_OUTPUT.contains(relative.getName(0).toString())) continue;
                Path copy = target.resolve(relative);
                Files.createDirectories(copy.getParent());
                Files.copy(file, copy);
            }
        }
        return target;
    }
}
