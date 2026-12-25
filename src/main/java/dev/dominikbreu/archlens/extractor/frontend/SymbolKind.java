package dev.dominikbreu.archlens.extractor.frontend;

/** What a {@link SymbolKey} names. */
public enum SymbolKind {
    /** Class, interface, object or another named type. */
    TYPE,
    /** Function, method, constructor or accessor. */
    CALLABLE,
    /** Kotlin property or Java field. */
    PROPERTY
}
