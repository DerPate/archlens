package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder.Chain;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.DataFlowPath;
import dev.dominikbreu.archlens.model.DataFlowSink;
import dev.dominikbreu.archlens.model.DataFlowStep;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DataFlowPathId;
import dev.dominikbreu.archlens.model.ids.EntrypointId;
import dev.dominikbreu.archlens.workflow.WorkflowGraph;
import dev.dominikbreu.archlens.workflow.WorkflowGraphBuilder;
import dev.dominikbreu.archlens.workflow.WorkflowLink;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PipelineGraphBuilderTest {

    private final PipelineGraphBuilder builder = new PipelineGraphBuilder();

    /**
     * R → B → A (terminal)
     *       ↘ C → D (deeper)
     *
     * Without prefix suppression: build() returns [(R,B,A), (R,B,C,D)].
     * With prefix suppression: (R,B,A) is a proper prefix of (R,B,C,D) — suppress it.
     * Expected: only [(R,B,C,D)] remains.
     */
    @Test
    void build_suppressesPrefixChainFromEarlyTerminatingFanoutBranch() {
        ArchitectureModel model = buildFanoutModel();

        List<Chain> chains = builder.build(model, 10);

        assertThat(chains)
                .as("prefix chain (R,B,A) suppressed; only (R,B,C,D) remains")
                .hasSize(1);
        assertThat(chains.get(0).segments).hasSize(4);
        assertThat(chains.get(0).segments.get(0).path.id.serialize()).isEqualTo("R##");
        assertThat(chains.get(0).segments.get(1).path.id.serialize()).isEqualTo("B##");
        assertThat(chains.get(0).segments.get(2).path.id.serialize()).isEqualTo("C##");
        assertThat(chains.get(0).segments.get(3).path.id.serialize()).isEqualTo("D##");
    }

    @Test
    void build_deduplicatesChainsThatHaveIdenticalEntrypointIdSequences() {
        ArchitectureModel model = buildDuplicateModel();

        List<Chain> chains = builder.build(model, 10);

        assertThat(chains)
                .as("two structurally identical chains collapsed to one")
                .hasSize(1);
    }

    @Test
    void build_retainsBothBranchesWhenNeitherIsAPrefixOfTheOther() {
        // R → A → C  (branch 1)
        // R → B → D  (branch 2, fan-out at root)
        // Neither (R,A,C) nor (R,B,D) is a prefix of the other — both retained.
        ArchitectureModel model = buildParallelFanoutModel();

        List<Chain> chains = builder.build(model, 10);

        assertThat(chains).as("both parallel branches retained").hasSize(2);
    }

    /** Compares with every combination of paths, of which those are dropped whose beginning a longer one shares. */
    @Test
    void chainsAreThoseOfAllCombinationsOfPaths() {
        Random random = new Random(1);
        for (int round = 0; round < 300; round++) {
            int entrypoints = 2 + random.nextInt(4);
            List<DataFlowPath> paths = new ArrayList<>();
            for (int e = 0; e < entrypoints; e++) {
                for (int k = random.nextInt(3); k >= 0; k--) paths.add(path("E" + e + "#p" + k, "E" + e));
            }
            for (DataFlowPath from : paths) {
                for (int k = random.nextInt(4); k > 0; k--) {
                    DataFlowPath to = paths.get(random.nextInt(paths.size()));
                    if (to != from) sink(from, to.id.serialize());
                }
            }
            ArchitectureModel model = model(paths);
            int maxDepth = 2 + random.nextInt(5);

            assertThat(entrypointsOf(builder.build(model, maxDepth)))
                    .as("round %d", round)
                    .doesNotHaveDuplicates()
                    .containsExactlyInAnyOrderElementsOf(allCombinations(model, maxDepth));
        }
    }

    @Test
    void entrypointsWithManyParametersMakeOneChain() {
        List<DataFlowPath> paths = new ArrayList<>();
        for (int e = 0; e < 8; e++) {
            for (int parameter = 0; parameter < 12; parameter++) {
                DataFlowPath path = path("E" + e + "#p" + parameter, "E" + e);
                for (int next = 0; e < 7 && next < 12; next++) sink(path, "E" + (e + 1) + "#p" + next);
                paths.add(path);
            }
        }

        List<Chain> chains = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> builder.build(model(paths), 32));

        assertThat(entrypointsOf(chains))
                .containsExactly(List.of("E0#", "E1#", "E2#", "E3#", "E4#", "E5#", "E6#", "E7#"));
        assertThat(chains.getFirst().limited).isFalse();
    }

    @Test
    void entrypointsThatAllLeadToEachOtherAreLimitedWithoutLosingAHandoff() {
        int listeners = 12;
        List<DataFlowPath> paths = new ArrayList<>();
        DataFlowPath start = path("R", "R");
        paths.add(start);
        for (int from = 0; from < listeners; from++) {
            DataFlowPath path = path("L" + from, "L" + from);
            sink(start, "L" + from);
            for (int to = 0; to < listeners; to++) if (to != from) sink(path, "L" + to);
            paths.add(path);
        }
        DataFlowPath other = path("O", "O");
        paths.add(other);
        paths.add(path("P", "P"));
        sink(other, "P");

        List<Chain> chains = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> builder.build(model(paths), 32));

        Set<String> handoffs = new HashSet<>();
        for (List<String> chain : entrypointsOf(chains)) {
            assertThat(chain).doesNotHaveDuplicates();
            for (int i = 1; i < chain.size(); i++) handoffs.add(chain.get(i - 1) + ">" + chain.get(i));
        }
        assertThat(handoffs).hasSize(listeners + listeners * (listeners - 1) + 1);
        assertThat(chains)
                .hasSizeLessThan(200)
                .allSatisfy(chain ->
                        assertThat(chain.limited).isEqualTo(!"O#".equals(chain.segments.getFirst().entrypoint.name)));
    }

    private ArchitectureModel model(List<DataFlowPath> paths) {
        ArchitectureModel model = new ArchitectureModel("test");
        paths.stream()
                .map(path -> path.entrypointId.serialize())
                .distinct()
                .forEach(id -> model.entrypoints.add(ep(id, EntrypointType.MESSAGING_CONSUMER)));
        model.dataFlowPaths.addAll(paths);
        return model;
    }

    private static List<List<String>> entrypointsOf(List<Chain> chains) {
        return chains.stream()
                .map(chain -> chain.segments.stream()
                        .map(segment -> segment.path.entrypointId.serialize())
                        .toList())
                .toList();
    }

    private static Set<List<String>> allCombinations(ArchitectureModel model, int maxDepth) {
        WorkflowGraph graph = new WorkflowGraphBuilder().build(model);
        List<List<DataFlowPath>> all = new ArrayList<>();
        for (DataFlowPath root : graph.rootPaths()) combine(List.of(root), graph, maxDepth, all);
        Set<List<String>> result = new LinkedHashSet<>();
        for (List<DataFlowPath> own : all) {
            List<DataFlowPath> trunk = own.subList(0, own.size() - 1);
            boolean shared = all.stream()
                    .anyMatch(other -> other.size() > own.size()
                            && other.subList(0, trunk.size()).equals(trunk));
            if (own.size() > 1 && !shared) {
                result.add(
                        own.stream().map(path -> path.entrypointId.serialize()).toList());
            }
        }
        return result;
    }

    private static void combine(
            List<DataFlowPath> chain, WorkflowGraph graph, int maxDepth, List<List<DataFlowPath>> all) {
        all.add(chain);
        if (chain.size() == maxDepth) return;
        for (WorkflowLink link : graph.linksFrom(chain.getLast().id.serialize())) {
            DataFlowPath next = graph.pathById().get(link.toPathId());
            if (chain.stream().anyMatch(path -> path.entrypointId.equals(next.entrypointId))) continue;
            List<DataFlowPath> longer = new ArrayList<>(chain);
            longer.add(next);
            combine(longer, graph, maxDepth, all);
        }
    }

    // ── model builders ────────────────────────────────────────────────────────

    /**
     * R → B → A (terminal)
     *       ↘ C → D (deeper)
     */
    private ArchitectureModel buildFanoutModel() {
        ArchitectureModel m = new ArchitectureModel("test");

        for (String id : List.of("R", "B", "A", "C", "D")) {
            m.entrypoints.add(ep(id, EntrypointType.MESSAGING_CONSUMER));
        }

        // R → B
        DataFlowPath pR = path("R", "R");
        sink(pR, "B");

        // B fans out to A and C
        DataFlowPath pB = path("B", "B");
        sink(pB, "A");
        sink(pB, "C");

        // A: terminal (no links)
        DataFlowPath pA = path("A", "A");

        // C → D
        DataFlowPath pC = path("C", "C");
        sink(pC, "D");

        // D: terminal
        DataFlowPath pD = path("D", "D");

        m.dataFlowPaths.addAll(List.of(pR, pB, pA, pC, pD));
        return m;
    }

    /**
     * R → A → C  (branch 1)
     * R → B → D  (branch 2)
     */
    private ArchitectureModel buildParallelFanoutModel() {
        ArchitectureModel m = new ArchitectureModel("test");

        for (String id : List.of("R", "A", "B", "C", "D")) {
            m.entrypoints.add(ep(id, EntrypointType.MESSAGING_CONSUMER));
        }

        DataFlowPath pR = path("R", "R");
        sink(pR, "A");
        sink(pR, "B");

        DataFlowPath pA = path("A", "A");
        sink(pA, "C");

        DataFlowPath pB = path("B", "B");
        sink(pB, "D");

        DataFlowPath pC = path("C", "C");
        DataFlowPath pD = path("D", "D");

        m.dataFlowPaths.addAll(List.of(pR, pA, pB, pC, pD));
        return m;
    }

    private ArchitectureModel buildDuplicateModel() {
        ArchitectureModel m = new ArchitectureModel("test");
        m.entrypoints.add(ep("EP1", EntrypointType.MESSAGING_CONSUMER));
        m.entrypoints.add(ep("EP2", EntrypointType.MESSAGING_CONSUMER));

        // Two paths from same entrypoint, different trackedName — both link to same downstream
        DataFlowPath pA = path("EP1#a", "EP1");
        sink(pA, "EP2");

        DataFlowPath pB = path("EP1#b", "EP1");
        sink(pB, "EP2");

        DataFlowPath pEP2 = path("EP2", "EP2");
        // terminal: no outgoing sinks

        m.dataFlowPaths.addAll(List.of(pA, pB, pEP2));
        return m;
    }

    private Entrypoint ep(String id, EntrypointType type) {
        Entrypoint e = new Entrypoint();
        e.id = EntrypointId.deserialize(id);
        e.name = id;
        e.type = type;
        return e;
    }

    private DataFlowPath path(String id, String entrypointId) {
        DataFlowPath p = new DataFlowPath();
        p.id = DataFlowPathId.deserialize(id);
        p.entrypointId = EntrypointId.deserialize(entrypointId);
        p.steps.add(new DataFlowStep(0, ComponentId.of("x"), "X", "m", "x"));
        return p;
    }

    private void sink(DataFlowPath from, String toPathId) {
        DataFlowSink s = new DataFlowSink();
        s.kind = DataFlowSink.Kind.MESSAGING;
        s.linkedPathIds.add(DataFlowPathId.deserialize(toPathId));
        from.sinks.add(s);
    }

    /**
     * Scheduler(ep:S) → stateCache STORE → ConsumerA(ep:A) → stateCache STORE → ConsumerB(ep:A, same ep)
     *
     * The second stateCache link re-uses ep:A (same entrypoint as segment 1). This is a STORE loop.
     * Entrypoint-level cycle detection must truncate the chain after (S, A) rather than emitting (S, A, A).
     */
    @Test
    void build_truncatesChainsWhereSameEntrypointRepeatsViaStoreSink() {
        ArchitectureModel m = new ArchitectureModel("test");

        // Use MESSAGING_CONSUMER for pS to avoid the SCHEDULER→CONSUMER background-data-feed filter
        m.entrypoints.add(ep("S", EntrypointType.MESSAGING_CONSUMER));
        m.entrypoints.add(ep("A", EntrypointType.MESSAGING_CONSUMER));

        // Two paths from ep:A, different tracked params
        DataFlowPath pA1 = path("A#star", "A");
        DataFlowPath pA2 = path("A#field", "A");

        // pS → stateCache → pA1
        DataFlowPath pS = path("S", "S");
        DataFlowSink storeSinkS = new DataFlowSink();
        storeSinkS.kind = DataFlowSink.Kind.STORE;
        storeSinkS.linkedPathIds.add(DataFlowPathId.deserialize("A#star"));
        pS.sinks.add(storeSinkS);

        // pA1 → stateCache → pA2 (same entrypoint as pA1 → loop)
        DataFlowSink storeSinkA = new DataFlowSink();
        storeSinkA.kind = DataFlowSink.Kind.STORE;
        storeSinkA.linkedPathIds.add(DataFlowPathId.deserialize("A#field"));
        pA1.sinks.add(storeSinkA);

        m.dataFlowPaths.addAll(List.of(pS, pA1, pA2));

        List<Chain> chains = builder.build(m, 10);

        // The only valid chain is (S → A), not (S → A → A)
        assertThat(chains)
                .as("STORE loop via same entrypoint produces exactly one chain")
                .hasSize(1);
        assertThat(chains.get(0).segments)
                .as("chain must be (S, A) — entrypoint-level cycle stops at the second A")
                .hasSize(2);
        assertThat(chains.get(0).segments.get(1).path.id.serialize()).isEqualTo("A##star");
    }

    /**
     * When the model's entrypoints list does NOT contain the CDI observer (e.g. stale JSON cache),
     * the path ID string itself must still be enough to classify the path as lifecycle and exclude it.
     * Path ID pattern: "ep:...#onShutdown:observer#trackedParam"
     */
    @Test
    void build_excludesLifecyclePathsByIdStringWhenEntrypointObjectIsMissing() {
        ArchitectureModel m = new ArchitectureModel("test");

        // Scheduler ep is in the model; observer ep is NOT registered in entrypoints
        m.entrypoints.add(ep("scheduler", EntrypointType.SCHEDULER));
        m.entrypoints.add(ep("consumer", EntrypointType.MESSAGING_CONSUMER));

        DataFlowPath schedulerPath = path("scheduler", "scheduler");
        // Scheduler links to both: a lifecycle path (whose ep is absent) and a real consumer path
        DataFlowSink toObserver = new DataFlowSink();
        toObserver.kind = DataFlowSink.Kind.STORE;
        toObserver.linkedPathIds.add(DataFlowPathId.deserialize("ep:com.example.Svc#onShutdown:observer#*"));
        schedulerPath.sinks.add(toObserver);

        DataFlowSink toConsumer = new DataFlowSink();
        toConsumer.kind = DataFlowSink.Kind.MESSAGING;
        toConsumer.linkedPathIds.add(DataFlowPathId.deserialize("consumer"));
        schedulerPath.sinks.add(toConsumer);

        // Lifecycle path — entrypointId absent from model.entrypoints
        DataFlowPath observerPath =
                path("ep:com.example.Svc#onShutdown:observer#*", "com.example.Svc#onShutdown:observer");

        DataFlowPath consumerPath = path("consumer", "consumer");

        m.dataFlowPaths.addAll(List.of(schedulerPath, observerPath, consumerPath));

        List<Chain> chains = builder.build(m, 10);

        assertThat(chains)
                .as("lifecycle path excluded even without registered entrypoint")
                .hasSize(1);
        assertThat(chains.get(0).segments.get(1).path.id.serialize())
                .as("only the consumer chain survives")
                .isEqualTo("consumer##");
    }

    @Test
    void build_excludesLifecycleObserverEntrypointsFromChains() {
        ArchitectureModel m = new ArchitectureModel("test");

        Entrypoint schedulerEp = new Entrypoint();
        schedulerEp.id = EntrypointId.deserialize("scheduler");
        schedulerEp.name = "run";
        schedulerEp.type = EntrypointType.SCHEDULER;
        m.entrypoints.add(schedulerEp);

        Entrypoint observerEp = new Entrypoint();
        observerEp.id = EntrypointId.deserialize("shutdown-observer");
        observerEp.name = "onShutdown";
        observerEp.type = EntrypointType.CDI_EVENT_OBSERVER;
        m.entrypoints.add(observerEp);

        Entrypoint dataObserverEp = new Entrypoint();
        dataObserverEp.id = EntrypointId.deserialize("data-observer");
        dataObserverEp.name = "onOrderCreated";
        dataObserverEp.type = EntrypointType.CDI_EVENT_OBSERVER;
        m.entrypoints.add(dataObserverEp);

        // Scheduler path links to both the shutdown observer and the data observer
        DataFlowPath schedulerPath = new DataFlowPath();
        schedulerPath.id = DataFlowPathId.deserialize("scheduler");
        schedulerPath.entrypointId = EntrypointId.deserialize("scheduler");
        schedulerPath.steps.add(new DataFlowStep(0, ComponentId.of("x"), "X", "run", "*"));

        DataFlowSink sinkToShutdown = new DataFlowSink();
        sinkToShutdown.kind = DataFlowSink.Kind.STORE;
        sinkToShutdown.linkedPathIds.add(DataFlowPathId.deserialize("shutdown-observer"));

        DataFlowSink sinkToData = new DataFlowSink();
        sinkToData.kind = DataFlowSink.Kind.MESSAGING;
        sinkToData.channel = "orders";
        sinkToData.linkedPathIds.add(DataFlowPathId.deserialize("data-observer"));

        schedulerPath.sinks.add(sinkToShutdown);
        schedulerPath.sinks.add(sinkToData);
        m.dataFlowPaths.add(schedulerPath);

        DataFlowPath shutdownPath = new DataFlowPath();
        shutdownPath.id = DataFlowPathId.deserialize("shutdown-observer");
        shutdownPath.entrypointId = EntrypointId.deserialize("shutdown-observer");
        shutdownPath.steps.add(new DataFlowStep(0, ComponentId.of("x"), "X", "onShutdown", "*"));
        m.dataFlowPaths.add(shutdownPath);

        DataFlowPath dataObserverPath = new DataFlowPath();
        dataObserverPath.id = DataFlowPathId.deserialize("data-observer");
        dataObserverPath.entrypointId = EntrypointId.deserialize("data-observer");
        dataObserverPath.steps.add(new DataFlowStep(0, ComponentId.of("x"), "X", "onOrderCreated", "*"));
        m.dataFlowPaths.add(dataObserverPath);

        List<Chain> chains = builder.build(m, 10);

        assertThat(chains)
                .as("only the chain to the data observer should survive")
                .hasSize(1);
        assertThat(chains.get(0).segments.get(1).entrypoint.id)
                .as("surviving chain's segment-1 is the data observer, not the shutdown observer")
                .isEqualTo(dataObserverEp.id);
    }
}
