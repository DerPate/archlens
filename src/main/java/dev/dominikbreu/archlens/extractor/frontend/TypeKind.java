package dev.dominikbreu.archlens.extractor.frontend;

/** How a type is declared, as opposed to its architectural role. */
public enum TypeKind {
    /** Ordinary class. */
    CLASS,
    /** Interface. */
    INTERFACE,
    /** Enum class. */
    ENUM,
    /** Annotation type. */
    ANNOTATION,
    /** Java record. */
    RECORD,
    /** Kotlin data class. */
    DATA_CLASS,
    /** Kotlin value class. */
    VALUE_CLASS,
    /** Kotlin object. */
    OBJECT,
    /** Kotlin companion object. */
    COMPANION,
    /** Kotlin file with top-level functions or properties, which it owns. */
    FILE
}
