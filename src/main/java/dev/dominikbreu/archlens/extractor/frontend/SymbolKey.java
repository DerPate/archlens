package dev.dominikbreu.archlens.extractor.frontend;

import java.util.Comparator;
import java.util.List;

/**
 * Names a declaration within a module. The same shape describes a declaration, the names under which
 * the other language knows it, and the target of a reference. Parameter types are part of the name, so
 * overloads differ; source locations are not.
 *
 * @param kind what is named
 * @param owner declaring type or source file, or empty for a type
 * @param name simple name, or the qualified name for a type
 * @param receiver extension receiver type, or {@code null}
 * @param parameterTypes parameter types of a callable, otherwise empty
 */
public record SymbolKey(SymbolKind kind, String owner, String name, String receiver, List<String> parameterTypes)
        implements Comparable<SymbolKey> {

    private static final Comparator<SymbolKey> ORDER = Comparator.comparing(SymbolKey::kind)
            .thenComparing(SymbolKey::owner)
            .thenComparing(SymbolKey::name)
            .thenComparing(SymbolKey::receiver, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(key -> key.parameterTypes().toString());

    /** Copies the parameter types. */
    public SymbolKey {
        parameterTypes = List.copyOf(parameterTypes);
    }

    /**
     * Names a type.
     *
     * @param qualifiedName fully qualified name
     * @return key of the type
     */
    public static SymbolKey type(String qualifiedName) {
        return new SymbolKey(SymbolKind.TYPE, "", qualifiedName, null, List.of());
    }

    /**
     * Names a callable.
     *
     * @param owner declaring type or source file
     * @param name simple name
     * @param receiver extension receiver type, or {@code null}
     * @param parameterTypes parameter types in order
     * @return key of the callable
     */
    public static SymbolKey callable(String owner, String name, String receiver, List<String> parameterTypes) {
        return new SymbolKey(SymbolKind.CALLABLE, owner, name, receiver, parameterTypes);
    }

    /**
     * Names a property or field without a receiver.
     *
     * @param owner declaring type or source file
     * @param name simple name
     * @return key of the property
     */
    public static SymbolKey property(String owner, String name) {
        return new SymbolKey(SymbolKind.PROPERTY, owner, name, null, List.of());
    }

    /**
     * Names the code that runs when a property is read, if there is any.
     *
     * @param property key of the property
     * @return key of its getter
     */
    public static SymbolKey getter(SymbolKey property) {
        return callable(property.owner(), "<get-" + property.name() + ">", property.receiver(), List.of());
    }

    /**
     * Names the code that runs when a property is written, if there is any.
     *
     * @param property key of the property
     * @param type type of the property, or {@code null} if unknown
     * @return key of its setter
     */
    public static SymbolKey setter(SymbolKey property, String type) {
        return callable(
                property.owner(),
                "<set-" + property.name() + ">",
                property.receiver(),
                List.of(type == null ? "?" : type));
    }

    /**
     * Orders keys by their parts, for results that do not depend on discovery order.
     *
     * @param other key to compare with
     * @return comparison result, consistent with {@link #equals}
     */
    @Override
    public int compareTo(SymbolKey other) {
        return ORDER.compare(this, other);
    }
}
