package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;

/**
 * Result of looking up a name.
 *
 * @param status whether the name identifies a declaration
 * @param candidates the declaration if resolved, all plausible ones if ambiguous, in a stable order
 */
public record Resolution(Status status, List<Symbol> candidates) {

    /** Result for a name no visible module declares. */
    public static final Resolution UNRESOLVED = new Resolution(Status.UNRESOLVED, List.of());

    /** How far a lookup got. */
    public enum Status {
        /** Exactly one declaration has the name. */
        RESOLVED,
        /** Several declarations have the name. */
        AMBIGUOUS,
        /** No declaration has the name. */
        UNRESOLVED
    }

    /** Copies the candidates. */
    public Resolution {
        candidates = List.copyOf(candidates);
    }
}
