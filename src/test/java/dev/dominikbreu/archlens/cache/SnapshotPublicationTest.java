package dev.dominikbreu.archlens.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.IndexReport;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Which snapshot readers get after each kind of run, also after a restart. */
class SnapshotPublicationTest {

    @TempDir
    Path directory;

    @Test
    void aPartialResultNeverHidesACompleteOne() throws Exception {
        ModelCache.Publication first = publish("One", true);
        assertThat(first.active()).isEqualTo(first.attempt());
        assertThat(active()).isEqualTo("One");

        ModelCache.Publication second = publish("Two", false);
        assertThat(second.active()).isEqualTo(first.attempt());
        assertThat(second.attempt().complete()).isFalse();
        assertThat(active()).isEqualTo("One");
        assertThat(selected(second.workspaceId(), second.attempt().id())).contains("Two");

        ModelCache.Publication third = publish("Three", false);
        assertThat(third.active()).isEqualTo(first.attempt());
        assertThat(selected(third.workspaceId(), third.attempt().id())).contains("Three");
        assertThat(selected(third.workspaceId(), second.attempt().id())).isEmpty();
        assertThat(graphFiles()).hasSize(2);

        ModelCache.Publication fourth = publish("Four", true);
        assertThat(fourth.active()).isEqualTo(fourth.attempt());
        assertThat(active()).isEqualTo("Four");
        assertThat(selected(fourth.workspaceId(), first.attempt().id())).isEmpty();
        // The latest partial result stays available next to the complete one.
        assertThat(selected(fourth.workspaceId(), third.attempt().id())).contains("Three");
        assertThat(new ModelCache(directory.toString()).snapshots(fourth.workspaceId()))
                .containsExactly(fourth.attempt(), third.attempt());
    }

    @Test
    void withoutACompleteResultTheLatestPartialOneIsActive() throws Exception {
        ModelCache.Publication first = publish("One", false);
        assertThat(first.active()).isEqualTo(first.attempt());
        ModelCache.Publication second = publish("Two", false);

        assertThat(second.active()).isEqualTo(second.attempt());
        assertThat(active()).isEqualTo("Two");
        assertThat(graphFiles()).hasSize(1);
    }

    @Test
    void theRunningServerSwitchesLikeARestartedOne() throws Exception {
        ModelCache cache = new ModelCache(directory.toString());
        cache.store(model("One", true));
        assertThat(only(cache.graph())).isEqualTo("One");
        String partial = cache.publish(model("Two", false), () -> {}).attempt().id();

        assertThat(only(cache.graph())).isEqualTo("One");
        assertThat(cache.inWorkspace(null, partial, () -> onlyIn(cache))).contains("Two");
        assertThat(only(cache.graph())).isEqualTo("One");
        assertThat(cache.inWorkspace(null, "20260101T000000Z-00000000", () -> "x"))
                .isEmpty();
        assertThat(cache.inWorkspace(null, "../../etc", () -> "x")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(
            value = SnapshotStore.Step.class,
            names = {"WRITTEN", "VALIDATED", "PLACED", "MARKED"})
    void aRunThatEndsBeforeActivationChangesNothing(SnapshotStore.Step end) throws Exception {
        ModelCache.Publication first = publish("One", true);
        ModelCache cache = new ModelCache(directory.toString());
        cache.graph();
        cache.observer = step -> {
            if (step == end) throw new CancellationException();
        };

        assertThatThrownBy(() -> cache.publish(model("Two", true), () -> {})).isInstanceOf(CancellationException.class);

        assertThat(only(cache.graph())).isEqualTo("One");
        assertThat(active()).isEqualTo("One");
        cache.observer = _ -> {};
        ModelCache.Publication next = cache.publish(model("Three", false), () -> {});
        assertThat(next.active()).isEqualTo(first.attempt());
        // Whatever the ended run left behind is gone.
        assertThat(files()).filteredOn(name -> !name.startsWith(".lock")).hasSize(3);
    }

    @Test
    void theCallerCanStillCancelRightBeforeActivation() throws Exception {
        publish("One", true);
        ModelCache cache = new ModelCache(directory.toString());

        assertThatThrownBy(() -> cache.publish(model("Two", true), () -> {
                    throw new CancellationException();
                }))
                .isInstanceOf(CancellationException.class);

        assertThat(active()).isEqualTo("One");
        assertThat(graphFiles()).hasSize(1);
    }

    @Test
    void interruptedWorkspaceSwitchFollowsTheManifestOnRestart() throws Exception {
        var first = publish("First", true);
        ModelCache cache = new ModelCache(directory.toString());
        ArchitectureModel next = model("Second", true);
        next.workspacePath = "/work/billing";
        Path marker = directory.resolve("active-workspace.txt");
        cache.observer = step -> {
            if (step == SnapshotStore.Step.MARKED) throw new CancellationException();
        };
        assertThatThrownBy(() -> cache.store(next)).isInstanceOf(CancellationException.class);
        assertThat(active()).isEqualTo("First");
        assertThat(cache.snapshots(null)).containsExactly(first.active());
        cache.observer = _ -> {};
        String workspace = cache.store(next);
        // As if the writer exited after committing, before it shortened the marker.
        Files.writeString(marker, workspace + "\n" + next.report.snapshotId + "\n" + first.workspaceId());
        assertThat(active()).isEqualTo("Second");
        assertThat(selected(first.workspaceId(), first.active().id())).contains("First");
    }

    @Test
    void failedMarkerReplacementPreservesTheManifestAndGraph() throws Exception {
        ModelCache cache = new ModelCache(directory.toString());
        var first = cache.publish(model("First", true), () -> {});
        String workspace = first.workspaceId();
        String id = first.active().id();
        Path manifest = directory.resolve("workspaces").resolve(workspace).resolve("snapshots.v3.json");
        String before = Files.readString(manifest);
        Path marker = directory.resolve("active-workspace.txt");
        Path saved = Files.move(marker, directory.resolve("saved"));
        Files.createDirectory(marker);
        try {
            assertThatThrownBy(() -> cache.store(model("Second", true))).isInstanceOf(IOException.class);
        } finally {
            Files.delete(marker);
            Files.move(saved, marker);
        }
        assertThat(Files.readString(manifest)).isEqualTo(before);
        assertThat(graphFiles()).singleElement().asString().contains(id);
        for (ModelCache reader : List.of(cache, new ModelCache(directory.toString()))) {
            assertThat(only(reader.graph())).isEqualTo("First");
            assertThat(reader.inWorkspace(workspace, id, () -> onlyIn(reader))).contains("First");
        }
        cache.store(model("Third", true));
        assertThat(active()).isEqualTo("Third");
        assertThat(graphFiles()).singleElement().asString().doesNotContain(id);
    }

    @Test
    void readersRevalidateBothCachedGraphsAndKeepTheSelectedGraphDuringACall() throws Exception {
        ModelCache reader = new ModelCache(directory.toString());
        var first = reader.publish(model("First", true), () -> {});
        String workspace = first.workspaceId();
        assertThat(only(reader.graph())).isEqualTo("First");
        var other = new ModelCache(directory.toString());
        assertThat(other.inWorkspace(workspace, () -> onlyIn(other))).contains("First");
        var second = publish("Second", true);
        for (ModelCache cache : List.of(reader, other)) {
            assertThat(cache.snapshots(null)).containsExactly(second.active());
            assertThat(cache.inWorkspace(workspace, first.active().id(), () -> onlyIn(cache)))
                    .isEmpty();
            assertThat(cache.inWorkspace(workspace, () -> onlyIn(cache))).contains("Second");
            assertThat(only(cache.graph())).isEqualTo("Second");
        }
        var partial = publish("Partial", false);
        assertThat(reader.inWorkspace(null, partial.attempt().id(), () -> {
                    assertThat(onlyIn(reader)).isEqualTo("Partial");
                    try {
                        publish("Replacement", false);
                        assertThat(reader.graph().retainedSnapshots())
                                .containsExactly(second.active(), partial.attempt());
                    } catch (IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                    return onlyIn(reader);
                }))
                .contains("Partial");
        assertThat(reader.inWorkspace(null, partial.attempt().id(), () -> onlyIn(reader)))
                .isEmpty();
        String retained = reader.snapshots(null).getLast().id();
        assertThat(reader.inWorkspace(workspace, retained, () -> onlyIn(reader)))
                .contains("Replacement");
        assertThat(only(reader.graph())).isEqualTo("Second");
    }

    @Test
    void aFileCutOffByACrashIsNeverRead() throws Exception {
        String workspace = publish("One", true).workspaceId();
        Path folder = directory.resolve("workspaces").resolve(workspace);
        Files.writeString(folder.resolve("architecture-graph.v3.20990101T000000Z-ffffffff.graphson"), "{\"id\":");
        Files.writeString(folder.resolve(".staging-1"), "{");

        assertThat(active()).isEqualTo("One");
        publish("Two", true);
        assertThat(graphFiles()).hasSize(1);
    }

    @Test
    void readersFollowASnapshotThatIsReplacedMeanwhile() throws Exception {
        publish("One", true);
        ModelCache reader = new ModelCache(directory.toString());
        reader.beforeRead = () -> {
            reader.beforeRead = () -> {};
            try {
                publish("Two", true);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        };

        assertThat(only(reader.graph())).isEqualTo("Two");
    }

    @Test
    void theReportBelongsToTheSnapshotAndToNoQuery() throws Exception {
        ArchitectureModel model = model("One", false);
        model.report.stageMillis.put("java-scan", 12L);
        ModelCache.Publication published = new ModelCache(directory.toString()).publish(model, () -> {});
        GraphQuery graph = new ModelCache(directory.toString()).graph();

        GraphQuery.SnapshotReport report = graph.report().orElseThrow();
        assertThat(report.snapshotId()).isEqualTo(published.attempt().id());
        assertThat(report.status()).isEqualTo("partial");
        assertThat(report.stageMillis()).containsEntry("java-scan", 12L);
        assertThat(report.coverage()).singleElement().satisfies(coverage -> {
            assertThat(coverage.module()).isEqualTo("shop");
            assertThat(coverage.discovered()).isEqualTo(3);
            assertThat(coverage.failed()).isEqualTo(1);
        });
        assertThat(graph.diagnostics(null, null, "error", null)).hasSize(1);
        assertThat(graph.diagnostics("shop", "kotlin", null, "syntax")).hasSize(1);
        assertThat(graph.diagnostics("other", null, null, null)).isEmpty();

        assertThat(graph.summary().nodeCount()).isEqualTo(1);
        assertThat(graph.findNodes(null, null, Map.of(), 0)).hasSize(1);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private ModelCache.Publication publish(String component, boolean complete) throws IOException {
        return new ModelCache(directory.toString()).publish(model(component, complete), () -> {});
    }

    private static ArchitectureModel model(String name, boolean complete) {
        ArchitectureModel model = new ArchitectureModel("/work/shop");
        Component component = new Component();
        component.id = ComponentId.of(name);
        component.name = name;
        component.type = ComponentType.SERVICE;
        model.components.add(component);
        int failed = complete ? 0 : 1;
        model.report.coverage.add(new IndexReport.Coverage("shop", "kotlin", null, 3, 3 - failed, failed, null));
        if (!complete) {
            model.report.diagnostics.add(new IndexReport.Diagnostic(
                    "shop", "kotlin", "error", "syntax", "Expecting '}'", "src/main/kotlin/A.kt", 7));
        }
        return model;
    }

    private String active() throws IOException {
        return only(new ModelCache(directory.toString()).graph());
    }

    private java.util.Optional<String> selected(String workspace, String snapshot) throws IOException {
        ModelCache cache = new ModelCache(directory.toString());
        return cache.inWorkspace(workspace, snapshot, () -> onlyIn(cache));
    }

    private static String onlyIn(ModelCache cache) {
        try {
            return only(cache.graph());
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String only(GraphQuery graph) {
        return graph.allComponentNodes().getFirst().name();
    }

    private List<String> files() throws IOException {
        try (Stream<Path> found = Files.walk(directory.resolve("workspaces"))) {
            return found.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .toList();
        }
    }

    private List<String> graphFiles() throws IOException {
        return files().stream().filter(name -> name.endsWith(".graphson")).toList();
    }

    @Test
    void anUnreadableSnapshotListCostsNoSnapshot() throws Exception {
        String workspace = publish("One", true).workspaceId();
        Path manifest = directory.resolve("workspaces").resolve(workspace).resolve("snapshots.v3.json");
        String content = Files.readString(manifest);
        Files.delete(manifest);
        // Reading a directory fails like reading a file that is locked.
        Files.createDirectory(manifest);

        assertThatThrownBy(() -> publish("Two", true)).isInstanceOf(IOException.class);

        Files.delete(manifest);
        Files.writeString(manifest, content);
        assertThat(active()).isEqualTo("One");
    }
}
