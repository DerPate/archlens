package dev.dominikbreu.archlens.extractor.frontend;

/** How a declaration uses another. */
public enum ReferenceKind {
    /** Invocation of a function or method. */
    CALL,
    /** Construction of an object. */
    CONSTRUCTION,
    /** Mention of a type, which proves no execution. */
    TYPE_USE,
    /** Read of a property or field. */
    READ,
    /** Write of a property or field. */
    WRITE
}
