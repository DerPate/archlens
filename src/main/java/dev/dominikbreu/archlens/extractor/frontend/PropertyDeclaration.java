package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.List;

/**
 * A Kotlin property or Java field.
 *
 * @param key canonical key
 * @param aliases further JVM names, including accessors
 * @param type declared or inferred type, or {@code null} if it could not be determined
 * @param mutable whether it can be reassigned
 * @param traits further properties of the declaration
 * @param location source location
 */
public record PropertyDeclaration(
        SymbolKey key,
        List<SymbolKey> aliases,
        String type,
        boolean mutable,
        List<PropertyTrait> traits,
        SourceLocation location)
        implements Declaration {
    /** Copies the lists. */
    public PropertyDeclaration {
        aliases = List.copyOf(aliases);
        traits = List.copyOf(traits);
    }
}
