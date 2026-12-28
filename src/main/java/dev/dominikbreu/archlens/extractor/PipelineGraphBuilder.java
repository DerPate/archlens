package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.DataFlowPath;
import dev.dominikbreu.archlens.model.DataFlowSink;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.tracing.Spans;
import dev.dominikbreu.archlens.workflow.WorkflowGraph;
import dev.dominikbreu.archlens.workflow.WorkflowGraphBuilder;
import dev.dominikbreu.archlens.workflow.WorkflowLink;
import io.opentelemetry.api.trace.Span;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds ordered pipeline chains by traversing {@link DataFlowSink#linkedPathIds} forward
 * from root paths (paths with no incoming linker pointer).
 *
 * <p>A chain is a sequence of {@link Segment}s, where each segment carries the resolved
 * {@link DataFlowPath}, the {@link DataFlowSink} that linked the previous segment to this
 * one (null for the root), and the resolved {@link Entrypoint}.
 */
public class PipelineGraphBuilder {

    /** Most chains listed for one entrypoint in every order; if there are more, only their handoffs are shown. */
    private static final int MAX_CHAINS = 100;

    /** Most beginnings of chains tried for one entrypoint, which also limits those that are left out. */
    private static final int MAX_VISITED = 100 * MAX_CHAINS;

    /** Creates a builder. */
    public PipelineGraphBuilder() {}

    /** One pipeline phase: a path plus the sink that bridged the previous phase. */
    public static final class Segment {
        /** The data-flow path for this phase. */
        public final DataFlowPath path;
        /** Sink in the previous segment that linked to this segment, or null for the root. */
        public final DataFlowSink incomingSink;
        /** Typed workflow link from the previous segment, or null for the root. */
        public final WorkflowLink incomingLink;
        /** Entrypoint that owns this phase's path. */
        public final Entrypoint entrypoint;

        /**
         * Creates a segment.
         *
         * @param path          data-flow path for this phase
         * @param incomingSink  sink from the previous segment, or null for the root
         * @param entrypoint    entrypoint that owns this path
         */
        public Segment(DataFlowPath path, DataFlowSink incomingSink, Entrypoint entrypoint) {
            this(path, incomingSink, null, entrypoint);
        }

        /**
         * Creates a segment with typed workflow-link metadata.
         *
         * @param path          data-flow path for this phase
         * @param incomingSink  sink from the previous segment, or null for the root
         * @param incomingLink  typed workflow link from the previous segment, or null for the root
         * @param entrypoint    entrypoint that owns this path
         */
        public Segment(DataFlowPath path, DataFlowSink incomingSink, WorkflowLink incomingLink, Entrypoint entrypoint) {
            this.path = path;
            this.incomingSink = incomingSink;
            this.incomingLink = incomingLink;
            this.entrypoint = entrypoint;
        }
    }

    /** Ordered list of segments forming a single pipeline. */
    public static final class Chain {
        /** Segments in traversal order; first element is always the root. */
        public final List<Segment> segments = new ArrayList<>();

        /** Whether more chains start at the same entrypoint than are listed. Every handoff they consist of is. */
        public boolean limited;

        /** Creates an empty chain. */
        public Chain() {}
    }

    /**
     * Builds the chains reachable in the model: one for each order in which entrypoints follow each other. An
     * entrypoint is part of a chain at most once. If more than {@value #MAX_CHAINS} start at an entrypoint, as with
     * listeners that all use the same tables, they are replaced by fewer chains that show every handoff between two
     * entrypoints reached from there. These are marked {@link Chain#limited}.
     *
     * @param model     architecture model whose {@code dataFlowPaths} carry {@code linkedPathIds}
     * @param maxDepth  hard cap on segments per chain
     * @return chains in deterministic insertion order
     */
    public List<Chain> build(ArchitectureModel model, int maxDepth) {
        if (model == null || model.dataFlowPaths == null || model.dataFlowPaths.isEmpty()) {
            return List.of();
        }
        return Spans.traced("pipeline.build", () -> {
            WorkflowGraph workflowGraph = Spans.traced("pipeline.workflow-graph", () -> {
                WorkflowGraph wf = new WorkflowGraphBuilder().build(model);
                Span.current().setAttribute("roots", wf.rootPaths().size());
                Span.current().setAttribute("links", wf.totalLinks());
                return wf;
            });

            return Spans.traced("pipeline.chains", () -> {
                Map<String, Map<String, Step>> starts = new LinkedHashMap<>();
                for (DataFlowPath root : workflowGraph.rootPaths()) {
                    starts.computeIfAbsent(entrypointKey(root), _ -> new LinkedHashMap<>())
                            .put(root.id.serialize(), new Step(segment(root, null, null, workflowGraph), null));
                }
                List<Chain> result = new ArrayList<>();
                for (Map.Entry<String, Map<String, Step>> start : starts.entrySet()) {
                    Walk walk = new Walk(workflowGraph, maxDepth);
                    walk.follow(start.getValue(), new HashSet<>(Set.of(start.getKey())));
                    result.addAll(
                            walk.exceeded ? handoffChains(start.getValue(), workflowGraph, maxDepth) : walk.found);
                }
                Span.current().setAttribute("chains", result.size());
                return result;
            });
        });
    }

    /** A segment and how it was reached. Chains with the same beginning share it. */
    private record Step(Segment segment, Step previous) {
        int length() {
            return previous == null ? 1 : previous.length() + 1;
        }

        boolean passes(String entrypoint) {
            for (Step at = this; at != null; at = at.previous) {
                if (entrypointKey(at.segment.path).equals(entrypoint)) return true;
            }
            return false;
        }

        Chain chain() {
            Chain chain = new Chain();
            for (Step at = this; at != null; at = at.previous) chain.segments.addFirst(at.segment);
            return chain;
        }
    }

    /**
     * Finds the chains from one entrypoint. An entrypoint has a path for each of its parameters. All paths by which
     * the same entrypoints follow each other are followed together, because they make the same chain.
     *
     * <p>A chain ends where nothing follows or an entrypoint would repeat. It is left out if another path leads
     * further from the segment before its last: of (R, B, A) and (R, B, C, D) only the second remains.
     */
    private static final class Walk {
        private final WorkflowGraph graph;
        private final int maxDepth;
        private final List<Chain> found = new ArrayList<>();
        private int visited;
        /** Whether there are too many chains to list, in which case {@link #found} is of no use. */
        private boolean exceeded;

        private Walk(WorkflowGraph graph, int maxDepth) {
            this.graph = graph;
            this.maxDepth = maxDepth;
        }

        /**
         * Follows all paths of the entrypoint reached last.
         *
         * @param at steps to these paths by path id
         * @param passed entrypoints of the chain so far
         * @return number of segments that can still follow each path
         */
        private Map<String, Integer> follow(Map<String, Step> at, Set<String> passed) {
            Map<String, Integer> remaining = new HashMap<>();
            at.keySet().forEach(path -> remaining.put(path, 0));
            if (++visited > MAX_VISITED) exceeded = true;
            if (exceeded || passed.size() >= maxDepth) return remaining;

            Map<String, Map<String, Step>> next = new LinkedHashMap<>();
            at.forEach((id, step) -> {
                for (WorkflowLink link : graph.linksFrom(id)) {
                    String entrypoint = entrypointKey(graph.pathById().get(link.toPathId()));
                    if (passed.contains(entrypoint)) continue;
                    next.computeIfAbsent(entrypoint, _ -> new LinkedHashMap<>())
                            .computeIfAbsent(link.toPathId(), _ -> next(step, link, graph));
                }
            });
            Map<String, Integer> following = new HashMap<>();
            for (Map.Entry<String, Map<String, Step>> entry : next.entrySet()) {
                passed.add(entry.getKey());
                following.putAll(follow(entry.getValue(), passed));
                passed.remove(entry.getKey());
                if (exceeded) return remaining;
            }
            for (String id : at.keySet()) {
                for (WorkflowLink link : graph.linksFrom(id)) {
                    Integer after = following.get(link.toPathId());
                    if (after != null) remaining.merge(id, after + 1, Math::max);
                }
            }
            next.values().forEach(paths -> addEnding(at, paths.keySet(), remaining, following));
            return remaining;
        }

        /** Adds the chain that ends with one of the given paths of an entrypoint, if there is one. */
        private void addEnding(
                Map<String, Step> at,
                Set<String> ends,
                Map<String, Integer> remaining,
                Map<String, Integer> following) {
            for (Map.Entry<String, Step> step : at.entrySet()) {
                if (remaining.get(step.getKey()) != 1) continue;
                for (WorkflowLink link : graph.linksFrom(step.getKey())) {
                    if (!ends.contains(link.toPathId()) || following.get(link.toPathId()) != 0) continue;
                    found.add(next(step.getValue(), link, graph).chain());
                    if (found.size() > MAX_CHAINS) exceeded = true;
                    return;
                }
            }
        }
    }

    /**
     * Lists chains from one entrypoint that together show each handoff between two entrypoints, reached on the
     * shortest way, instead of all orders in which these can follow each other.
     */
    private static List<Chain> handoffChains(Map<String, Step> start, WorkflowGraph graph, int maxDepth) {
        Map<String, Step> reached = new LinkedHashMap<>(start);
        Deque<Step> open = new ArrayDeque<>(start.values());
        while (!open.isEmpty()) {
            Step step = open.poll();
            for (WorkflowLink link : following(step, graph, maxDepth)) {
                if (reached.containsKey(link.toPathId())) continue;
                Step next = next(step, link, graph);
                reached.put(link.toPathId(), next);
                open.add(next);
            }
        }

        Set<Handoff> shown = new HashSet<>();
        List<Chain> chains = new ArrayList<>();
        for (Step from : reached.values()) {
            Step last = unseen(from, shown, graph, maxDepth);
            while (last != null) {
                Step longer = last;
                while (longer != null) {
                    last = longer;
                    longer = unseen(last, shown, graph, maxDepth);
                }
                Chain chain = last.chain();
                chain.limited = true;
                chains.add(chain);
                last = unseen(from, shown, graph, maxDepth);
            }
        }
        return chains;
    }

    /** One entrypoint that hands off to another. */
    private record Handoff(String from, String to) {}

    /** Continues with a handoff that isn't shown yet, or returns {@code null} if there is none. */
    private static Step unseen(Step step, Set<Handoff> shown, WorkflowGraph graph, int maxDepth) {
        for (WorkflowLink link : following(step, graph, maxDepth)) {
            DataFlowPath to = graph.pathById().get(link.toPathId());
            if (shown.add(new Handoff(entrypointKey(step.segment.path), entrypointKey(to)))) {
                return next(step, link, graph);
            }
        }
        return null;
    }

    /** Returns the links that continue a chain without repeating an entrypoint. */
    private static List<WorkflowLink> following(Step step, WorkflowGraph graph, int maxDepth) {
        if (step.length() >= maxDepth) return List.of();
        return graph.linksFrom(step.segment.path.id.serialize()).stream()
                .filter(link -> !step.passes(entrypointKey(graph.pathById().get(link.toPathId()))))
                .toList();
    }

    private static Step next(Step step, WorkflowLink link, WorkflowGraph graph) {
        DataFlowPath to = graph.pathById().get(link.toPathId());
        return new Step(segment(to, incomingSink(step.segment.path, link), link, graph), step);
    }

    private static Segment segment(DataFlowPath path, DataFlowSink sink, WorkflowLink link, WorkflowGraph graph) {
        Entrypoint entrypoint =
                path.entrypointId == null ? null : graph.entrypointById().get(path.entrypointId);
        return new Segment(path, sink, link, entrypoint);
    }

    /** Identifies the entrypoint of a path, or the path itself if its entrypoint is unknown. */
    private static String entrypointKey(DataFlowPath path) {
        return path.entrypointId != null ? path.entrypointId.serialize() : "path:" + path.id.serialize();
    }

    private static DataFlowSink incomingSink(DataFlowPath current, WorkflowLink link) {
        DataFlowSink.Kind expected = expectedSinkKind(link.kind());
        if (expected == null) return null;
        for (DataFlowSink sink : current.sinks) {
            if (sink.linkedPathIds == null
                    || !sink.linkedPathIds.contains(
                            dev.dominikbreu.archlens.model.ids.DataFlowPathId.deserialize(link.toPathId()))) continue;
            if (sink.kind == expected) return sink;
        }
        return null;
    }

    private static DataFlowSink.Kind expectedSinkKind(WorkflowLink.Kind linkKind) {
        return switch (linkKind) {
            case MESSAGING -> DataFlowSink.Kind.MESSAGING;
            case EVENT_BUS -> DataFlowSink.Kind.EVENT_BUS;
            case STATE_HANDOFF -> DataFlowSink.Kind.STORE;
            case PERSISTENCE_HANDOFF -> DataFlowSink.Kind.PERSISTENCE;
            default -> null;
        };
    }
}
