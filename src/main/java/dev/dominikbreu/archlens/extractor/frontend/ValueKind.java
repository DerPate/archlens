package dev.dominikbreu.archlens.extractor.frontend;

/** What a {@link Value} stands for. */
public enum ValueKind {
    /** Parameter of the callable or variable it captured; {@code this} for the receiver of an extension. */
    PARAMETER,
    /** Content of a property, wherever it is declared. */
    PROPERTY,
    /** Constant text. */
    LITERAL,
    /** A lambda or a reference to a function, which can run later. */
    FUNCTION,
    /** Result of a call. */
    RESULT,
    /** Something that none of the other kinds describes. It is only reported when it is written somewhere. */
    UNKNOWN,
    /** Argument of a call. */
    ARGUMENT,
    /** Object on which a call is made. */
    RECEIVER,
    /** Variable that a function declared inside the callable takes over from it. */
    CAPTURE,
    /** Result of the callable. */
    RETURN,
    /** Function value being called. */
    INVOKED
}
