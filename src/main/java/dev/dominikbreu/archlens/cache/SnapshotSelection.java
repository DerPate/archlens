package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Chooses the nodes of a graph export that may not contain all of them.
 *
 * <p>No node is kept without what it belongs to: an entrypoint comes with its component, a data flow with its
 * entrypoint and all its sinks, and a message with its sender and its receiver. What does not fit is left out as a
 * whole. The single steps of data flows come last, and always all steps of a flow or none.
 *
 * @param nodeIds the nodes to export, including internal ones, which do not count towards the limit
 * @param omitted how many nodes are left out, by label and without internal ones
 */
record SnapshotSelection(Set<GraphNodeId> nodeIds, Map<String, Integer> omitted) {

    /** Without a requested limit, single steps of data flows are added up to this number of nodes. */
    static final int DEFAULT_LIMIT = 5000;

    private static final int MAX_LIMIT = 50_000;

    /** A node to choose from; {@code internal} ones are never shown to users. */
    record Node(GraphNodeId id, String label, boolean internal) {}

    /** An edge that may tie two nodes together. */
    record Link(GraphNodeId from, GraphNodeId to, String label) {}

    /** Endpoints first, so that a small limit still shows what an application offers. */
    private static final List<String> ORDER = List.of(
            "Application", "Deployment", "Entrypoint", "Interface", "Component", "DataFlowPath", "DataFlowSink");

    private static final Set<String> DETAILS =
            Set.of("DataFlowStep", "DataFlowNode", "DataFlowBranch", "DataFlowBranchArm");

    private static final Set<String> DETAIL_LINKS =
            Set.of("HAS_DATA_STEP", "HAS_FLOW_NODE", "HAS_BRANCH", "HAS_BRANCH_ARM");

    /** Links whose source makes no sense without the target. */
    private static final Set<String> SOURCE_NEEDS_TARGET = Set.of(
            "STARTS_AT",
            "EXPOSES",
            "DEPLOYS",
            "REACHES",
            "AT_COMPONENT",
            "ON_FIELD",
            "LINKS_TO",
            "WORKFLOW_LINK",
            "HAS_SEGMENT",
            "OPERATES_ON_ENTITY");

    /** Links whose target makes no sense without the source. */
    private static final Set<String> TARGET_NEEDS_SOURCE = Set.of(
            "OWNS",
            "ORIGINATES",
            "REACHES",
            "LINKS_TO",
            "WORKFLOW_LINK",
            "PERFORMS_PERSISTENCE_OPERATION",
            "HAS_TRANSACTION_BOUNDARY",
            "DECLARES_TRANSACTION_CONFIG",
            "DECLARES_PERSISTENCE_UNIT",
            "USES_PERSISTENCE_UNIT",
            "USES_DATASOURCE",
            "CONNECTS_TO",
            "CONFIGURED_BY",
            "USES_EXTERNAL_TYPE");

    /**
     * Chooses the nodes to export.
     *
     * @param nodes all nodes of the graph
     * @param links all edges of the graph
     * @param requestedLimit the most nodes to export, or 0 to leave out nothing but single steps of data flows
     * @return the chosen nodes
     */
    static SnapshotSelection of(List<Node> nodes, List<Link> links, int requestedLimit) {
        boolean requested = requestedLimit > 0;
        int limit = requested ? Math.min(requestedLimit, MAX_LIMIT) : DEFAULT_LIMIT;
        Map<GraphNodeId, String> labels = new HashMap<>();
        for (Node node : nodes) labels.put(node.id(), node.label());
        Map<GraphNodeId, Set<GraphNodeId>> needs = new HashMap<>();
        Map<GraphNodeId, Set<GraphNodeId>> details = new HashMap<>();
        for (Link link : links) {
            if (SOURCE_NEEDS_TARGET.contains(link.label())) add(needs, link.from(), link.to());
            // Components use each other, but external systems are only there because a component uses them.
            boolean usesOther = "DEPENDS_ON".equals(link.label()) && !"Component".equals(labels.get(link.to()));
            if (usesOther || TARGET_NEEDS_SOURCE.contains(link.label())) add(needs, link.to(), link.from());
            if (DETAIL_LINKS.contains(link.label())) add(details, link.from(), link.to());
        }

        Set<GraphNodeId> kept = new LinkedHashSet<>();
        for (GraphNodeId id : structure(nodes)) {
            if (!kept.contains(id)) addWhole(kept, reachable(id, needs), requested ? limit : Integer.MAX_VALUE);
        }
        for (Node node : nodes) {
            if (!"DataFlowPath".equals(node.label()) || !kept.contains(node.id())) continue;
            addWhole(kept, reachable(node.id(), details), limit);
        }

        Map<String, Integer> omitted = new TreeMap<>();
        for (Node node : nodes) {
            if (!node.internal() && !kept.contains(node.id())) omitted.merge(node.label(), 1, Integer::sum);
        }
        for (Node node : nodes) {
            if (node.internal() && kept.containsAll(needs.getOrDefault(node.id(), Set.of()))) kept.add(node.id());
        }
        return new SnapshotSelection(kept, omitted);
    }

    private static List<GraphNodeId> structure(List<Node> nodes) {
        Map<Integer, List<GraphNodeId>> byRank = new TreeMap<>();
        for (Node node : nodes) {
            if (node.internal() || DETAILS.contains(node.label())) continue;
            int rank = ORDER.indexOf(node.label());
            byRank.computeIfAbsent(rank < 0 ? ORDER.size() : rank, ignored -> new ArrayList<>())
                    .add(node.id());
        }
        return byRank.values().stream().flatMap(Collection::stream).toList();
    }

    private static void addWhole(Set<GraphNodeId> kept, Set<GraphNodeId> group, int limit) {
        long added = group.stream().filter(id -> !kept.contains(id)).count();
        if (kept.size() + added <= limit) kept.addAll(group);
    }

    private static Set<GraphNodeId> reachable(GraphNodeId start, Map<GraphNodeId, Set<GraphNodeId>> links) {
        Set<GraphNodeId> found = new LinkedHashSet<>(Set.of(start));
        Deque<GraphNodeId> open = new ArrayDeque<>(found);
        while (!open.isEmpty()) {
            for (GraphNodeId next : links.getOrDefault(open.remove(), Set.of())) {
                if (found.add(next)) open.add(next);
            }
        }
        return found;
    }

    private static void add(Map<GraphNodeId, Set<GraphNodeId>> links, GraphNodeId from, GraphNodeId to) {
        links.computeIfAbsent(from, ignored -> new LinkedHashSet<>()).add(to);
    }
}
