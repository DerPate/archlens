package dev.dominikbreu.archlens.extractor.frontend;

/** How far the search for the target of a name got. */
public enum ResolutionStatus {
    /** Exactly one declaration has the name. */
    RESOLVED,
    /** One declaration is likely, but the evidence is incomplete. */
    INFERRED,
    /** Several declarations have the name. */
    AMBIGUOUS,
    /** No declaration has the name. */
    UNRESOLVED
}
