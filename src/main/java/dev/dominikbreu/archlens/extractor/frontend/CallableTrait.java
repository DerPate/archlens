package dev.dominikbreu.archlens.extractor.frontend;

/** Traits of a callable that matter for how it runs. */
public enum CallableTrait {
    /** Kotlin {@code suspend} function, which can pause without blocking its thread. */
    SUSPENDING,
    /** Compose function, which describes a part of the user interface. */
    COMPOSABLE,
    /** Has no code of its own, so that a subtype decides what runs. */
    ABSTRACT
}
