package dev.dominikbreu.archlens.cache;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.mcp.tools.QueryArchitectureGraphTool;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.ids.AppId;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import dev.dominikbreu.archlens.model.ids.EntrypointId;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Assumed relationships are stored, but followed only on request. */
class UncertainRelationshipsTest {
    private static final GraphNodeId SERVICE = GraphNodeId.of("app.Service");
    private static final GraphNodeId PORT = GraphNodeId.of("app.Port");
    private static final GraphNodeId MAIL = GraphNodeId.of("app.Mail");
    private static final GraphNodeId GUESS = GraphNodeId.of("app.Guess");

    private static final GraphNodeId JOB = GraphNodeId.of("app.Job");
    private static final GraphNodeId CALLBACK = GraphNodeId.of("app.Callback");

    @TempDir
    Path cache;

    private ModelCache reloaded;
    private GraphQuery graph;

    @BeforeEach
    void store() throws Exception {
        ArchitectureModel model = new ArchitectureModel("ws");
        AppEntry app = new AppEntry();
        app.id = AppId.of("shop");
        app.name = "shop";
        model.applications.add(app);
        for (GraphNodeId id : List.of(SERVICE, PORT, MAIL, GUESS, JOB, CALLBACK)) {
            Component component = new Component();
            component.id = ComponentId.of(id.serialize());
            component.name = id.serialize();
            component.qualifiedName = id.serialize();
            component.type = ComponentType.SERVICE;
            component.module = app.id;
            model.components.add(component);
        }
        Entrypoint main = new Entrypoint();
        main.componentId = ComponentId.of("app.Service");
        main.id = new EntrypointId(main.componentId, "main", "");
        main.name = "main";
        main.type = EntrypointType.MAIN_METHOD;
        model.entrypoints.add(main);
        model.callEdges.add(call("app.Service", "app.Port", CallEdge.RESOLVED, "interface"));
        model.callEdges.add(call("app.Port", "app.Mail", CallEdge.INFERRED, "implementation"));
        model.callEdges.add(run("app.Service", "app.Job", CallEdge.Execution.LAUNCHED));
        model.callEdges.add(run("app.Service", "app.Callback", CallEdge.Execution.REGISTERED));
        Dependency guess = new Dependency();
        guess.fromId = ComponentId.of("app.Service");
        guess.toId = ComponentId.of("app.Guess");
        guess.id = DependencyId.of(guess.fromId, guess.toId);
        guess.mayExecute = false;
        guess.resolution = "unresolved";
        model.dependencies.add(guess);
        new ModelCache(cache.toString()).store(model);
        reloaded = new ModelCache(cache.toString());
        graph = reloaded.graph();
    }

    @Test
    void pathsFollowConfirmedTargetsUnlessAskedForMore() {
        assertThat(graph.paths(SERVICE, PORT, 5, 10)).isNotEmpty();
        assertThat(graph.paths(SERVICE, MAIL, 5, 10)).isEmpty();
        assertThat(graph.paths(SERVICE, GUESS, 5, 10)).isEmpty();
        assertThat(graph.paths(SERVICE, MAIL, 5, 10, true)).hasSize(1);
        assertThat(graph.paths(SERVICE, GUESS, 5, 10, true)).hasSize(1);
    }

    @Test
    void impactFollowsConfirmedSourcesUnlessAskedForMore() {
        assertThat(graph.impactedBy(MAIL, 5, 10)).isEmpty();
        assertThat(graph.impactedBy(MAIL, 5, 10, true))
                .extracting(node -> node.id())
                .contains(SERVICE, PORT);
    }

    @Test
    void anAssumedCallMakesNothingReachable() {
        assertThat(graph.node(PORT).properties()).containsEntry("entrypointReachable", true);
        assertThat(graph.node(MAIL).properties()).containsEntry("entrypointReachable", false);
        assertThat(graph.node(GUESS).properties()).containsEntry("entrypointReachable", false);
    }

    @Test
    void aRegistrationIsNoCallAndMakesNothingReachable() {
        assertThat(graph.findEdges("CALLS", Map.of("execution", "launched"), 10))
                .hasSize(1);
        assertThat(graph.findEdges("REGISTERS", Map.of("execution", "registered"), 10))
                .hasSize(1);
        assertThat(graph.findEdges("CALLS", Map.of("execution", "registered"), 10))
                .isEmpty();
        assertThat(graph.findEdges("CALLS", Map.of("dispatch", "interface"), 10))
                .allSatisfy(edge -> assertThat(edge.properties()).doesNotContainKey("execution"));
        assertThat(graph.node(JOB).properties()).containsEntry("entrypointReachable", true);
        assertThat(graph.node(CALLBACK).properties()).containsEntry("entrypointReachable", false);
        assertThat(graph.paths(SERVICE, JOB, 5, 10)).hasSize(1);
        assertThat(graph.paths(SERVICE, CALLBACK, 5, 10)).isEmpty();
        assertThat(graph.paths(SERVICE, CALLBACK, 5, 10, true)).hasSize(1);
        assertThat(graph.impactedBy(CALLBACK, 5, 10)).isEmpty();
    }

    private static CallEdge run(String from, String to, CallEdge.Execution execution) {
        CallEdge edge = call(from, to, CallEdge.RESOLVED, null);
        edge.execution = execution;
        return edge;
    }

    @Test
    void theToolShowsTheEvidenceAndTakesTheRequest() {
        QueryArchitectureGraphTool tool = new QueryArchitectureGraphTool(reloaded);
        assertThat(tool.execute(Map.of("action", "neighborhood", "nodeId", "app.Mail", "direction", "in"))
                        .text())
                .contains("resolution=inferred", "dispatch=implementation");
        Map<String, Object> path = Map.of("action", "paths", "fromId", "app.Service", "toId", "app.Mail");
        assertThat(tool.execute(path).text()).contains("No graph paths");
        Map<String, Object> asked = new java.util.HashMap<>(path);
        asked.put("includeInferred", true);
        assertThat(tool.execute(asked).text()).contains("app.Port");
        assertThat(tool.execute(Map.of("action", "impacted_by", "nodeId", "app.Mail", "includeInferred", true))
                        .text())
                .contains("app.Service");
    }

    private static CallEdge call(String from, String to, String resolution, String dispatch) {
        CallEdge edge = new CallEdge();
        edge.id = from + to;
        edge.fromComponentId = ComponentId.of(from);
        edge.toComponentId = ComponentId.of(to);
        edge.fromMethod = "main";
        edge.toMethod = "send";
        edge.callKind = "direct";
        edge.resolution = resolution;
        edge.ambiguous = !CallEdge.RESOLVED.equals(resolution);
        edge.dispatch = dispatch;
        return edge;
    }
}
