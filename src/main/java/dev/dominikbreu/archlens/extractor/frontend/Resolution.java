package dev.dominikbreu.archlens.extractor.frontend;

import java.util.List;

/**
 * Result of looking up a name.
 *
 * @param status whether the name identifies a declaration
 * @param candidates the declaration if resolved, all plausible ones if ambiguous, in a stable order
 */
public record Resolution(ResolutionStatus status, List<Symbol> candidates) {

    /** Result for a name no visible module declares. */
    public static final Resolution UNRESOLVED = new Resolution(ResolutionStatus.UNRESOLVED, List.of());

    /** Copies the candidates. */
    public Resolution {
        candidates = List.copyOf(candidates);
    }
}
