package dev.dominikbreu.archlens.extractor.frontend;

/** Kinds of callables. */
public enum CallableKind {
    /** Member of a type. */
    METHOD,
    /** Kotlin top-level function, owned by its file. */
    FUNCTION,
    /** Constructor. */
    CONSTRUCTOR,
    /** Function declared inside another callable, including members of its local and anonymous types. */
    LOCAL_FUNCTION,
    /** Lambda or anonymous function. */
    LAMBDA
}
