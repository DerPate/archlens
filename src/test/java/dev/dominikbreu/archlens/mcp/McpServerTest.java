package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.cache.ModelCache;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers the McpServer tool/prompt specification wiring and the template helper without starting the
 * blocking stdio transport.
 */
class McpServerTest {

    @TempDir
    Path tempDir;

    @Test
    void serverVersion_matchesProjectVersion() {
        assertThat(McpServer.SERVER_VERSION).isNotBlank().isNotEqualTo("unknown");
    }

    @Test
    void buildToolSpecifications_registersEveryTool() {
        List<McpServerFeatures.SyncToolSpecification> specs = new McpServer().buildToolSpecifications();

        assertThat(specs).hasSizeGreaterThanOrEqualTo(20).allSatisfy(spec -> {
            assertThat(spec.tool().name()).isNotBlank();
            assertThat(spec.tool().title()).isNotBlank();
            assertThat(spec.tool().description()).isNotBlank();
            assertThat(spec.tool().inputSchema())
                    .containsEntry("type", "object")
                    .doesNotContainKey("$schema");
            assertThat(spec.tool().outputSchema()).isNotNull();
            assertThat(spec.tool().outputSchema()).containsEntry("type", "object");
        });
        assertThat(specs.stream().map(s -> s.tool().name()))
                .contains(
                        "index_workspace",
                        "list_apps",
                        "find_entrypoints",
                        "query_architecture_graph",
                        "answer_architecture_question",
                        "compile_architecture_question_to_okf",
                        "export_graph_data",
                        "export_graph_viewer");
    }

    @Test
    void stableMode_wrapsCollectionSchemasInNamedObjects() {
        McpSchema.Tool entrypoints = tool(new McpServer(), "find_entrypoints");

        assertThat(entrypoints.outputSchema())
                .containsEntry("type", "object")
                .extractingByKey("required")
                .isEqualTo(List.of("entrypoints"));
        assertThat(properties(entrypoints).get("entrypoints"))
                .isInstanceOfSatisfying(Map.class, schema -> assertThat(schema).containsEntry("type", "array"));
    }

    @Test
    void answerArchitectureQuestionSchema_exposesQuestionInputAndInterpretationOutput() {
        McpSchema.Tool tool = tool(new McpServer(), "answer_architecture_question");

        assertThat(tool.inputSchema()).extractingByKey("properties").isInstanceOfSatisfying(Map.class, props -> {
            assertThat(props).containsKey("question");
            assertThat(((Map<?, ?>) props.get("family")).get("description").toString())
                    .contains("endpoint_context")
                    .contains("relationship");
        });
        assertThat(tool.outputSchema()).extractingByKey("properties").isInstanceOfSatisfying(Map.class, props -> {
            assertThat(props)
                    .containsKeys(
                            "request",
                            "interpretation",
                            "queryPlan",
                            "evidenceChain",
                            "clarifications",
                            "suggestedQuestions");
        });
    }

    @Test
    void detectUseCasesSchema_allowsNullForFieldsTheToolEmitsAsNull() {
        // DetectUseCasesTool puts a plain null for type and channelOrPath when the entrypoint has
        // neither an HTTP path nor a channel (schedulers, main methods, entity-event listeners).
        // Declaring them as bare "string" made the whole tool fail output validation on any
        // workspace containing one such entrypoint.
        McpSchema.Tool tool = tool(new McpServer(), "detect_use_cases");

        Map<?, ?> useCases = (Map<?, ?>) properties(tool).get("useCases");
        Map<?, ?> itemProperties = (Map<?, ?>) ((Map<?, ?>) useCases.get("items")).get("properties");
        assertThat(((Map<?, ?>) itemProperties.get("channelOrPath")).get("type"))
                .isEqualTo(List.of("string", "null"));
        assertThat(((Map<?, ?>) itemProperties.get("type")).get("type")).isEqualTo(List.of("string", "null"));
    }

    @Test
    void compileQuestionToOkfSchema_requiresReviewedResultAndExposesWriteOutcome() {
        McpSchema.Tool tool = tool(new McpServer(), "compile_architecture_question_to_okf");

        assertThat(tool.inputSchema()).extractingByKey("required").isEqualTo(List.of("result"));
        assertThat((Map<String, Object>) tool.inputSchema().get("properties"))
                .containsKeys("result", "projectPath", "bundlePath", "templatePath", "allowOverwrite");
        assertThat(properties(tool))
                .containsKeys("status", "conceptPath", "indexPath", "logPath", "semanticKey", "warnings");
    }

    @Test
    void buildPromptSpecifications_registersPrompts() {
        List<McpServerFeatures.SyncPromptSpecification> prompts = new McpServer().buildPromptSpecifications();

        assertThat(prompts)
                .isNotEmpty()
                .allSatisfy(p -> assertThat(p.prompt().name()).isNotBlank());
        assertThat(prompts)
                .extracting(prompt -> prompt.prompt().name())
                .contains("answer_maintenance_question", "compile_architecture_question_knowledge");
    }

    @Test
    void stableCollectionHandler_returnsSchemaValidError_forUnindexedWorkspace() {
        McpServerFeatures.SyncToolSpecification entrypoints = specification(emptyServer(), "find_entrypoints");

        var result = entrypoints.callHandler().apply(null, new McpSchema.CallToolRequest("find_entrypoints", Map.of()));

        assertThat(result.content()).isNotEmpty();
        assertThat(result.structuredContent()).isEqualTo(Map.of("entrypoints", List.of()));
        assertThat(result.isError()).isTrue();
    }

    @Test
    void stableGraphSchema_andHandler_useActionSpecificObjectWrappers() {
        McpServer server = emptyServer();
        McpSchema.Tool graphTool = tool(server, "query_architecture_graph");

        assertThat(graphTool.outputSchema()).containsEntry("type", "object");
        assertThat(properties(graphTool)).containsKeys("action", "nodes", "edges", "paths");

        var result = specification(server, "query_architecture_graph")
                .callHandler()
                .apply(null, new McpSchema.CallToolRequest("query_architecture_graph", Map.of("action", "find_nodes")));

        assertThat(result.structuredContent()).isEqualTo(Map.of("action", "find_nodes", "nodes", List.of()));
        assertThat(result.isError()).isFalse();
    }

    @Test
    void fillTemplate_substitutesArgs_andStripsUnknownPlaceholders() {
        String filled = McpServer.fillTemplate("Hello {name}, see {missing} and {leftover}", Map.of("name", "World"));
        assertThat(filled).contains("Hello World").doesNotContain("{name}").doesNotContain("{leftover}");
    }

    @Test
    void fillTemplate_treatsNullValueAsEmpty() {
        java.util.Map<String, Object> args = new java.util.HashMap<>();
        args.put("v", null);
        assertThat(McpServer.fillTemplate("x={v}", args)).isEqualTo("x=");
    }

    @Test
    void everyQueryToolAcceptsAnOptionalWorkspaceId() {
        for (var spec : new McpServer().buildToolSpecifications()) {
            if ("index_workspace".equals(spec.tool().name())) {
                assertThat((Map<String, Object>) spec.tool().outputSchema().get("properties"))
                        .containsKey("workspaceId");
                continue;
            }
            assertThat((Map<String, Object>) spec.tool().inputSchema().get("properties"))
                    .as(spec.tool().name())
                    .containsKey("workspaceId");
            Object required = spec.tool().inputSchema().getOrDefault("required", List.of());
            assertThat((List<String>) required).as(spec.tool().name()).doesNotContain("workspaceId");
        }
    }

    @Test
    void everyQueryToolRejectsAnUnknownWorkspaceId() {
        for (String id : List.of("0000000000000000-unknown", "../../elsewhere", "")) {
            for (var spec : emptyServer().buildToolSpecifications()) {
                String name = spec.tool().name();
                if ("index_workspace".equals(name)) continue;

                var result =
                        spec.callHandler().apply(null, new McpSchema.CallToolRequest(name, Map.of("workspaceId", id)));

                assertThat(result.isError()).as(name).isTrue();
                assertThat(((McpSchema.TextContent) result.content().getFirst()).text())
                        .as(name)
                        .contains("Unknown workspaceId");
                assertThat(result.structuredContent()).as(name).isInstanceOf(Map.class);
            }
        }
    }

    @Test
    void aRetiredSnapshotReportsItsReplacementEvenWhenCached() throws Exception {
        ModelCache reader = new ModelCache(tempDir.toString());
        ArchitectureModel model = new ArchitectureModel("shop");
        var first = reader.publish(model, () -> {});
        var next = new ModelCache(tempDir.toString()).publish(model, () -> {});
        var result = specification(new McpServer(reader), "list_apps")
                .callHandler()
                .apply(
                        null,
                        new McpSchema.CallToolRequest(
                                "list_apps", Map.of("snapshotId", first.active().id())));
        assertThat(result.isError()).isTrue();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text())
                .contains(
                        "Unknown snapshotId", first.active().id(), next.active().id());
    }

    private static McpSchema.Tool tool(McpServer server, String name) {
        return specification(server, name).tool();
    }

    private McpServer emptyServer() {
        return new McpServer(new ModelCache(tempDir.resolve("cache").toString()));
    }

    private static McpServerFeatures.SyncToolSpecification specification(McpServer server, String name) {
        return server.buildToolSpecifications().stream()
                .filter(spec -> name.equals(spec.tool().name()))
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> properties(McpSchema.Tool tool) {
        return (Map<String, Object>) tool.outputSchema().get("properties");
    }
}
