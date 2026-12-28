package dev.dominikbreu.archlens.model.ids;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Typed identity for an architecture component. Uses the qualified name, scoped to an application for Kotlin name collisions.
 *
 * @param qualifiedName the component name, including any application prefix
 */
public record ComponentId(String qualifiedName) {

    /**
     * Creates a {@code ComponentId} from a qualified name, or returns {@code null} if the name is {@code null}.
     *
     * @param qualifiedName the fully-qualified class name
     * @return the wrapped id, or {@code null}
     */
    public static ComponentId of(String qualifiedName) {
        return qualifiedName == null ? null : new ComponentId(qualifiedName);
    }

    /**
     * Identifies a component whose qualified name is shared by several declarations.
     *
     * @param application application owning the declaration
     * @param name qualified type or source file name
     * @return the application and name escaped like the owner of a callable
     */
    public static ComponentId scoped(AppId application, String name) {
        return new ComponentId(CallableId.escape(application.serialize()) + "|" + CallableId.escape(name));
    }

    /**
     * Deserializes a {@code ComponentId} from a JSON string value.
     *
     * @param value the JSON string
     * @return the deserialized id, or {@code null}
     */
    @JsonCreator
    public static ComponentId deserialize(String value) {
        return of(value);
    }

    /**
     * Serializes this id with any application prefix.
     *
     * @return the component id
     */
    @JsonValue
    public String serialize() {
        return qualifiedName;
    }
}
