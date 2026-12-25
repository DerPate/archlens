package dev.dominikbreu.archlens.extractor.frontend;

/** How a declaration uses another. */
public enum ReferenceKind {
    /** Invocation of a function, method or superclass constructor. */
    CALL,
    /** Construction of an object. */
    CONSTRUCTION,
    /** Read of a property or field. */
    READ,
    /** Write of a property or field. */
    WRITE,
    /** Function or property passed as a value, which does not run it. */
    CALLABLE_REFERENCE,
    /** Direct supertype. */
    SUPERTYPE,
    /** Type of a property or field. */
    PROPERTY_TYPE,
    /** Type of a constructor parameter. */
    CONSTRUCTOR_PARAMETER,
    /** Type of a function parameter or extension receiver. */
    PARAMETER_TYPE,
    /** Return type. */
    RETURN_TYPE,
    /** Mention of a type inside code. */
    TYPE_USE;

    /**
     * Tells code that runs its target from a mere mention.
     *
     * @return whether the target is executed when the reference is reached
     */
    public boolean executes() {
        return this == CALL || this == CONSTRUCTION;
    }
}
