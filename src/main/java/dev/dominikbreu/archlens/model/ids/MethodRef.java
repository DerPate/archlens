package dev.dominikbreu.archlens.model.ids;

/**
 * A component method as far as it is known. Indexes find candidates by component and name; the
 * identity then tells overloads apart. Where no declaration is known, all methods of the name qualify.
 *
 * @param component the component that declares the method
 * @param method the simple method name
 * @param callable identity of the method, or {@code null} if only its name is known
 */
public record MethodRef(ComponentId component, String method, CallableId callable) {

    /**
     * Refers to a method by name only.
     *
     * @param component the component that declares the method
     * @param method the simple method name
     */
    public MethodRef(ComponentId component, String method) {
        this(component, method, null);
    }

    /**
     * Refers to a method by name only.
     *
     * @param component the component that declares the method
     * @param method the simple method name
     * @return the method ref
     */
    public static MethodRef of(ComponentId component, String method) {
        return new MethodRef(component, method);
    }

    /**
     * Drops the identity, leaving the key indexes are built on.
     *
     * @return reference by name only
     */
    public MethodRef byName() {
        return callable == null ? this : new MethodRef(component, method);
    }

    /**
     * Tells whether evidence recorded for a callable of this component and name can belong to this method.
     *
     * @param other identity recorded with the evidence, or {@code null}
     * @return {@code false} only if both identities are known and differ
     */
    public boolean mayBe(CallableId other) {
        return callable == null || other == null || callable.equals(other);
    }
}
