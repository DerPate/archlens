package dev.dominikbreu.archlens.extractor.frontend;

/**
 * Where a value comes from or goes to.
 *
 * @param kind meaning of the other components
 * @param call number of the call for {@code RESULT}, {@code ARGUMENT}, {@code RECEIVER} and
 *     {@code INVOKED}, otherwise 0
 * @param symbol the property, function, or function that captures; otherwise {@code null}
 * @param name name of the parameter or captured variable, or the text; {@code null} if unknown. If only that
 *     is known, <code>{}</code> stands for the parameter that takes the lambda written behind a call
 */
public record Value(ValueKind kind, int call, SymbolKey symbol, String name) {
    /**
     * Describes a value known by its name.
     *
     * @param kind the kind
     * @param name name or text
     * @return the value
     */
    public static Value named(ValueKind kind, String name) {
        return new Value(kind, 0, null, name);
    }

    /**
     * Describes a value that belongs to a declaration.
     *
     * @param kind the kind
     * @param symbol the declaration
     * @return the value
     */
    public static Value of(ValueKind kind, SymbolKey symbol) {
        return new Value(kind, 0, symbol, null);
    }

    /**
     * Describes a value that belongs to a call.
     *
     * @param kind the kind
     * @param call number of the call
     * @return the value
     */
    public static Value of(ValueKind kind, int call) {
        return new Value(kind, call, null, null);
    }
}
