package dev.dominikbreu.archlens.cache;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A shop with an order endpoint whose message a billing listener receives, and an unrelated report endpoint. */
class SnapshotSelectionTest {

    private static final Set<String> DETAILS =
            Set.of("DataFlowStep", "DataFlowNode", "DataFlowBranch", "DataFlowBranchArm");

    private final List<SnapshotSelection.Node> nodes = new ArrayList<>();
    private final List<SnapshotSelection.Link> links = new ArrayList<>();

    @BeforeEach
    void shop() {
        // Details first, as the graph may return them in any order.
        flow("order", "orderPath", "orderSink", "Publisher", 6);
        flow("billing", "billingPath", "billingSink", "BillingRepository", 4);
        flow("report", "reportPath", "reportSink", "ReportRepository", 5);
        link("orderSink", "billingPath", "LINKS_TO");
        link("orderPath", "billingPath", "WORKFLOW_LINK");
        endpoint("order", "OrderController");
        endpoint("billing", "BillingListener");
        endpoint("report", "ReportController");
        node("Database", "ExternalSystem");
        link("BillingRepository", "Database", "DEPENDS_ON");
        node("shop", "Application");
        for (String component : List.of(
                "OrderController",
                "BillingListener",
                "ReportController",
                "Publisher",
                "BillingRepository",
                "ReportRepository",
                "Unused")) {
            node(component, "Component");
            link("shop", component, "OWNS");
        }
        node("chain", "PipelineChain");
        link("chain", "orderPath", "HAS_SEGMENT");
        link("chain", "billingPath", "HAS_SEGMENT");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 5, 8, 9, 10, 11, 12, 13, 15, 18, 20, 24, 30, 36, 100})
    void nothingIsKeptWithoutWhatItBelongsTo(int limit) {
        Set<String> kept = select(limit);

        for (SnapshotSelection.Link link : links) {
            String from = link.from().serialize();
            String to = link.to().serialize();
            switch (link.label()) {
                case "STARTS_AT", "AT_COMPONENT" -> assertTogether(kept, from, to);
                case "OWNS", "ORIGINATES", "HAS_DATA_STEP", "HAS_BRANCH", "HAS_BRANCH_ARM", "DEPENDS_ON" ->
                    assertTogether(kept, to, from);
                case "REACHES", "LINKS_TO", "WORKFLOW_LINK" -> {
                    assertTogether(kept, from, to);
                    assertTogether(kept, to, from);
                }
                case "HAS_SEGMENT" -> assertTogether(kept, from, to);
                default -> throw new AssertionError(link.label());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 5, 8, 13, 20, 24, 30})
    void aRequestedLimitIsKept(int limit) {
        assertThat(select(limit).stream().filter(id -> !"chain".equals(id))).hasSizeLessThanOrEqualTo(limit);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 18, 20, 24, 25, 28, 32})
    void theDetailsOfAFlowAreKeptCompletelyOrNotAtAll(int limit) {
        Set<String> kept = select(limit);

        for (String path : List.of("orderPath", "billingPath", "reportPath")) {
            List<String> details = nodes.stream()
                    .filter(node -> DETAILS.contains(node.label()))
                    .map(node -> node.id().serialize())
                    .filter(id -> id.startsWith(path))
                    .toList();
            assertThat(details.stream().filter(kept::contains).count()).isIn(0L, (long) details.size());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 70_000})
    void aLargeSystemIsKeptCompletelyIfTheLimitAllowsIt(int limit) {
        for (int i = 0; i < 60_000; i++) {
            node("orderPath:more" + i, "DataFlowStep");
            link("orderPath", "orderPath:more" + i, "HAS_DATA_STEP");
        }

        SnapshotSelection selection = SnapshotSelection.of(nodes, links, limit);

        assertThat(selection.omitted()).isEmpty();
        assertThat(selection.nodeIds()).hasSize(nodes.size());
    }

    @Test
    void aSmallLimitPrefersEndpointsToOtherComponents() {
        assertThat(select(4))
                .contains("shop")
                .containsAnyOf("order", "billing", "report")
                .doesNotContain("Unused");
    }

    @Test
    void whatIsLeftOutIsCountedWithoutInternalNodes() {
        SnapshotSelection all = SnapshotSelection.of(nodes, links, 100);
        SnapshotSelection one = SnapshotSelection.of(nodes, links, 1);

        assertThat(all.omitted()).isEmpty();
        assertThat(keep(all)).contains("chain").hasSize(nodes.size());
        assertThat(one.omitted())
                .containsEntry("Component", 7)
                .containsEntry("Entrypoint", 3)
                .doesNotContainKeys("Application", "PipelineChain");
    }

    private static void assertTogether(Set<String> kept, String node, String needed) {
        if (kept.contains(node))
            assertThat(kept).as("%s needs %s", node, needed).contains(needed);
    }

    private Set<String> select(int limit) {
        return keep(SnapshotSelection.of(nodes, links, limit));
    }

    private static Set<String> keep(SnapshotSelection selection) {
        return selection.nodeIds().stream().map(GraphNodeId::serialize).collect(Collectors.toSet());
    }

    private void endpoint(String name, String component) {
        node(name, "Entrypoint");
        link(name, component, "STARTS_AT");
        link(name, name + "Path", "ORIGINATES");
    }

    private void flow(String name, String path, String sink, String component, int steps) {
        for (int i = 0; i < steps; i++) {
            node(path + ":step" + i, "DataFlowStep");
            link(path, path + ":step" + i, "HAS_DATA_STEP");
        }
        node(path + ":branch", "DataFlowBranch");
        link(path, path + ":branch", "HAS_BRANCH");
        node(path + ":arm", "DataFlowBranchArm");
        link(path + ":branch", path + ":arm", "HAS_BRANCH_ARM");
        node(sink, "DataFlowSink");
        link(path, sink, "REACHES");
        link(sink, component, "AT_COMPONENT");
        node(path, "DataFlowPath");
    }

    private void node(String id, String label) {
        nodes.add(new SnapshotSelection.Node(GraphNodeId.of(id), label, "PipelineChain".equals(label)));
    }

    private void link(String from, String to, String label) {
        links.add(new SnapshotSelection.Link(GraphNodeId.of(from), GraphNodeId.of(to), label));
    }
}
