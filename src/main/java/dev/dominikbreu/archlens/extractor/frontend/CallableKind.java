package dev.dominikbreu.archlens.extractor.frontend;

/** Kinds of callables. */
public enum CallableKind {
    /** Member of a type. */
    METHOD,
    /** Kotlin top-level function, owned by its file. */
    FUNCTION,
    /** Constructor. */
    CONSTRUCTOR
}
