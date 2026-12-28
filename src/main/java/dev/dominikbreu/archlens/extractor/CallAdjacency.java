package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Adjacency index for outgoing call edges, keyed by caller component and method. */
public final class CallAdjacency {

    private final Map<MethodRef, List<CallEdge>> index;

    /**
     * Builds a call adjacency index from a collection of call edges.
     *
     * @param edges the call edges to index
     * @return the adjacency index
     */
    public static CallAdjacency build(Collection<CallEdge> edges) {
        Map<MethodRef, List<CallEdge>> index = new HashMap<>();
        for (CallEdge edge : edges) {
            index.computeIfAbsent(new MethodRef(edge.fromComponentId, edge.fromMethod), k -> new ArrayList<>())
                    .add(edge);
        }
        return new CallAdjacency(index);
    }

    private CallAdjacency(Map<MethodRef, List<CallEdge>> index) {
        this.index = index;
    }

    /**
     * Returns all outgoing call edges from the given component method.
     *
     * @param componentId the calling component
     * @param method the calling method name
     * @return the outgoing edges, or an empty list if none
     */
    public List<CallEdge> edges(ComponentId componentId, String method) {
        return edges(MethodRef.of(componentId, method));
    }

    /**
     * Returns the outgoing call edges of one method, leaving out those known to belong to an overload.
     *
     * @param method the method, with its identity if known
     * @return the matching entries, or an empty list if none
     */
    public List<CallEdge> edges(MethodRef method) {
        return index.getOrDefault(method.byName(), List.of()).stream()
                .filter(entry -> method.mayBe(entry.fromCallable))
                .toList();
    }
}
