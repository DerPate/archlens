package dev.dominikbreu.archlens.extractor.frontend;

/** What is known about a property besides its type and mutability. */
public enum PropertyTrait {
    /** Declared as a constructor parameter. */
    CONSTRUCTOR,
    /** Has a field of its own. A computed or delegated property has none. */
    STORED,
    /** Reads and writes go to a delegate object. */
    DELEGATED,
    /** Reading runs code of the declaration. */
    CUSTOM_GETTER,
    /** Writing runs code of the declaration. */
    CUSTOM_SETTER
}
