package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import spoon.reflect.declaration.CtType;

/** Mutable context passed through a single extraction pass to share indices and deduplication state. */
public final class ExtractionContext {

    /** The component index for the current extraction pass. */
    public final ComponentIndex components;

    private final IdentityHashMap<CtType<?>, Set<String>> sharedStateCache = new IdentityHashMap<>();
    private final Map<ComponentId, CtType<?>> types = new HashMap<>();
    /** Call edges created in this pass, by id. */
    final Map<String, CallEdge> callEdges = new HashMap<>();

    private final Set<String> seenIds = new HashSet<>();

    /**
     * Creates an extraction context with the given component index.
     *
     * @param components the component index for this pass
     */
    public ExtractionContext(ComponentIndex components) {
        this.components = components;
    }

    /**
     * Creates an extraction context that also knows the declarations of the module being analyzed.
     *
     * @param components the component index for this pass
     * @param types types of the module's Spoon model
     */
    public ExtractionContext(ComponentIndex components, Collection<CtType<?>> types) {
        this(components);
        types.forEach(type -> this.types.putIfAbsent(ComponentId.of(type.getQualifiedName()), type));
    }

    /**
     * Returns the declaration of a component of this module.
     *
     * @param id component id
     * @return the type, or {@code null} if another module declares it
     */
    public CtType<?> type(ComponentId id) {
        return types.get(id);
    }

    /**
     * Returns the shared-state field set for the given type, computing it on first access.
     *
     * @param type the Spoon type element
     * @param builder function to compute the field set if not yet cached
     * @return the cached or freshly computed field set
     */
    public Set<String> sharedStateFieldsFor(CtType<?> type, Function<CtType<?>, Set<String>> builder) {
        return sharedStateCache.computeIfAbsent(type, builder);
    }

    /**
     * Records an id as seen and returns whether it was new.
     *
     * @param id the id to record
     * @return true if the id was not previously seen; false if it was a duplicate
     */
    public boolean addSeenId(String id) {
        return seenIds.add(id);
    }
}
