package dev.dominikbreu.archlens.extractor.frontend;

/** Kinds of callables. */
public enum CallableKind {
    /** Member of a type. */
    METHOD,
    /** Kotlin top-level function, owned by its file. */
    FUNCTION,
    /** Constructor. */
    CONSTRUCTOR,
    /** Code that runs when a property is read or written: a custom getter or setter, or a delegate's. */
    ACCESSOR,
    /** Function declared inside another callable, including members of its local and anonymous types. */
    LOCAL_FUNCTION,
    /** Lambda or anonymous function. */
    LAMBDA
}
