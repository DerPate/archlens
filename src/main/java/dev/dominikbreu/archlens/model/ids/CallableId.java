package dev.dominikbreu.archlens.model.ids;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.List;

/**
 * Identity of a method, function or constructor declared in the workspace. It is built from the
 * module, the owner, the extension receiver, the name and the erased parameter types, and reads like
 * the declaration: {@code shop|com.x.Pricing#price(java.lang.String)}. Where the declaration is does
 * not matter, so an identity survives edits elsewhere in the file.
 *
 * @param value the serialized identity
 */
public record CallableId(String value) {
    /** Name of every constructor. */
    public static final String CONSTRUCTOR = "<init>";

    /**
     * Identifies a callable by its parts. Characters that separate the parts are escaped in names.
     *
     * @param module name of the declaring application or module
     * @param owner declaring type, or the source file of a top-level function
     * @param receiver extension receiver type, or {@code null}
     * @param name simple name, or {@link #CONSTRUCTOR}
     * @param parameterTypes erased parameter types in order
     * @return the identity
     */
    public static CallableId of(
            String module, String owner, String receiver, String name, List<String> parameterTypes) {
        String extended = receiver == null ? "" : "(" + escape(receiver) + ").";
        return new CallableId(escape(module) + "|" + escape(owner) + "#" + extended + escape(name) + "("
                + String.join(
                        ",", parameterTypes.stream().map(CallableId::escape).toList()) + ")");
    }

    private static String escape(String part) {
        StringBuilder result = new StringBuilder(part.length());
        for (char c : part.toCharArray()) {
            if ("%|#(),".indexOf(c) >= 0) {
                result.append('%').append(Integer.toHexString(c).toUpperCase(java.util.Locale.ROOT));
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

    /**
     * Tells whether a type declares the callable, which it may only have inherited.
     *
     * @param owner qualified type name
     * @return whether the type is the declaring one
     */
    public boolean isDeclaredIn(String owner) {
        return value.startsWith(escape(owner) + "#", value.indexOf('|') + 1);
    }

    /**
     * Restores an identity from its serialized form.
     *
     * @param value serialized identity, or {@code null}
     * @return the identity, or {@code null}
     */
    @JsonCreator
    public static CallableId deserialize(String value) {
        return value == null || value.isEmpty() ? null : new CallableId(value);
    }

    /**
     * Returns the serialized identity.
     *
     * @return text accepted by {@link #deserialize}
     */
    @JsonValue
    public String serialize() {
        return value;
    }
}
