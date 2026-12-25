package dev.dominikbreu.archlens.model;

import dev.dominikbreu.archlens.model.ids.ComponentId;
import dev.dominikbreu.archlens.model.ids.DependencyId;
import java.util.Set;
import java.util.TreeSet;

/**
 * Directed relationship from one architecture component to another.
 */
public class Dependency {
    /** Stable dependency identifier, usually derived from source and target identifiers. */
    public DependencyId id;
    /** Source component identifier. */
    public ComponentId fromId;
    /** Target component identifier. */
    public ComponentId toId;
    /** Relationship kind, for example injection, field-reference, or event. */
    public String kind;
    /** Evidence source used to derive the dependency. */
    public String derivedFrom;
    /** Evidence score in the range 0.0 to 1.0; this is not a statistical probability. */
    public double confidence;

    /** How the source uses the target, for example constructor-parameter or call, in a stable order. */
    public Set<String> origins = new TreeSet<>();
    /**
     * Whether the source may run the target. False if the dependency only says that the target is
     * mentioned; calls are then known separately.
     */
    public boolean mayExecute = true;
    /**
     * {@code inferred}, {@code ambiguous} or {@code unresolved} if the target is uncertain, or
     * {@code null} if it is known.
     */
    public String resolution;

    /** Creates an empty dependency for JSON deserialization. */
    public Dependency() {}
}
