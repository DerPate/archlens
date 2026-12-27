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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Builds ordered pipeline chains by traversing {@link DataFlowSink#linkedPathIds} forward
 * from root paths (paths with no incoming linker pointer).
 *
 * <p>A chain is a sequence of {@link Segment}s, where each segment carries the resolved
 * {@link DataFlowPath}, the {@link DataFlowSink} that linked the previous segment to this
 * one (null for the root), and the resolved {@link Entrypoint}.
 */
public class PipelineGraphBuilder {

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

        /** Creates an empty chain. */
        public Chain() {}
    }

    /**
     * Builds all chains reachable in the model. Each root path yields one or more chains
     * (one per fan-out branch). Cycles are broken when a path repeats in the current path stack.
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

            List<Chain> chains = Spans.traced("pipeline.dfs", () -> {
                List<Chain> raw = new ArrayList<>();
                PipelineWalk walk = new PipelineWalk(workflowGraph, raw, maxDepth);
                for (DataFlowPath p : workflowGraph.rootPaths()) {
                    extend(new ArrayList<>(), p, null, null, walk, new LinkedHashSet<>(), new LinkedHashSet<>());
                }
                Span.current().setAttribute("raw-chains", raw.size());
                return raw;
            });

            return Spans.traced("pipeline.dedup", () -> {
                List<Chain> result = removeDuplicateChains(removePrefixChains(chains));
                Span.current().setAttribute("final-chains", result.size());
                return result;
            });
        });
    }

    /**
     * Suppresses early-terminating fan-out branches. When a path fans out to branch A (terminal)
     * and branch B→C (deeper), the builder emits both (root,...,A) and (root,...,B,C). The
     * (root,...,A) chain is removed because its trunk (all segments except its own terminal) is
     * a leading subsequence of the longer chain, making it a redundant truncation.
     *
     * <p>Uses {@code prefixLen = size - 1} rather than {@code size}: at the fan-out point, branch
     * A and branch B diverge by definition, so a full-length prefix match would never fire. Only
     * the shared trunk (everything before the terminal) needs to match.
     */
    List<Chain> removePrefixChains(List<Chain> chains) {
        List<List<String>> paths = chains.stream().map(this::segmentPathIds).toList();
        // The longest chain of each beginning. Beginnings share their nodes, so that long chains stay cheap.
        Beginning root = new Beginning();
        for (List<String> path : paths) {
            Beginning at = root;
            at.longest = Math.max(at.longest, path.size());
            for (String id : path) {
                at = at.next.computeIfAbsent(id, _ -> new Beginning());
                at.longest = Math.max(at.longest, path.size());
            }
        }

        List<Chain> result = new ArrayList<>(chains.size());
        for (int i = 0; i < chains.size(); i++) {
            List<String> path = paths.get(i);
            Beginning trunk = root;
            for (String id : path.subList(0, path.size() - 1)) trunk = trunk.next.get(id);
            if (path.size() == 1 || trunk.longest <= path.size()) result.add(chains.get(i));
        }
        return result;
    }

    /** Path ids that one or more chains start with. */
    private static final class Beginning {
        final Map<String, Beginning> next = new HashMap<>();
        /** Number of segments of the longest of these chains. */
        int longest;
    }

    private List<Chain> removeDuplicateChains(List<Chain> chains) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Chain> result = new ArrayList<>();
        for (Chain c : chains) {
            if (seen.add(chainKey(c))) {
                result.add(c);
            }
        }
        return result;
    }

    private String chainKey(Chain c) {
        StringBuilder sb = new StringBuilder();
        for (Segment s : c.segments) {
            if (!sb.isEmpty()) sb.append('|');
            String epId;
            if (s.entrypoint != null) {
                epId = s.entrypoint.id.serialize();
            } else {
                epId = (s.path != null && s.path.entrypointId != null ? s.path.entrypointId.serialize() : "");
            }
            sb.append(epId != null ? epId : "");
        }
        return sb.toString();
    }

    private List<String> segmentPathIds(Chain c) {
        List<String> ids = new ArrayList<>(c.segments.size());
        for (Segment s : c.segments) ids.add(s.path.id.serialize());
        return ids;
    }

    /** Invariant state for a single pipeline DFS expansion. */
    private record PipelineWalk(WorkflowGraph workflowGraph, List<Chain> out, int maxDepth) {}

    private void extend(
            List<Segment> prefix,
            DataFlowPath current,
            DataFlowSink incomingSink,
            WorkflowLink incomingLink,
            PipelineWalk walk,
            LinkedHashSet<String> stack,
            LinkedHashSet<String> epStack) {
        if (current == null) return;
        if (stack.contains(current.id.serialize())) {
            // path-level cycle — emit chain up to here
            emit(prefix, walk.out());
            return;
        }
        // Entrypoint-level cycle: same entrypoint appearing twice means a STORE loop
        // (e.g. defaultStateCalculation → stateCache → defaultStateCalculation).
        String epId = current.entrypointId != null ? current.entrypointId.serialize() : null;
        if (epId != null && !prefix.isEmpty() && epStack.contains(epId)) {
            emit(prefix, walk.out());
            return;
        }
        Segment seg = new Segment(
                current,
                incomingSink,
                incomingLink,
                walk.workflowGraph().entrypointById().get(current.entrypointId));
        List<Segment> nextPrefix = new ArrayList<>(prefix);
        nextPrefix.add(seg);

        if (nextPrefix.size() >= walk.maxDepth()) {
            emit(nextPrefix, walk.out());
            return;
        }

        boolean fannedOut = fanOutFrom(current, epId, nextPrefix, walk, stack, epStack);
        if (!fannedOut) emit(nextPrefix, walk.out());
    }

    private boolean fanOutFrom(
            DataFlowPath current,
            String epId,
            List<Segment> nextPrefix,
            PipelineWalk walk,
            LinkedHashSet<String> stack,
            LinkedHashSet<String> epStack) {
        LinkedHashSet<String> nextStack = new LinkedHashSet<>(stack);
        nextStack.add(current.id.serialize());
        LinkedHashSet<String> nextEpStack = new LinkedHashSet<>(epStack);
        if (epId != null) nextEpStack.add(epId);
        boolean fannedOut = false;
        for (WorkflowLink link : walk.workflowGraph().linksFrom(current.id.serialize())) {
            DataFlowPath next = walk.workflowGraph().pathById().get(link.toPathId());
            if (next == null) continue;
            fannedOut = true;
            extend(nextPrefix, next, incomingSink(current, link), link, walk, nextStack, nextEpStack);
        }
        return fannedOut;
    }

    private DataFlowSink incomingSink(DataFlowPath current, WorkflowLink link) {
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

    private void emit(List<Segment> segments, List<Chain> out) {
        if (segments.size() < 2) return; // a chain of one isn't a pipeline
        Chain c = new Chain();
        c.segments.addAll(segments);
        out.add(c);
    }
}
