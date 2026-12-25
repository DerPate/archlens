package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.List;

/**
 * A function, method or constructor.
 *
 * @param key canonical key, including the parameter types
 * @param aliases further JVM names
 * @param kind kind of callable
 * @param enclosing callable or property whose code contains this one, or {@code null}
 * @param parameterNames parameter names in order
 * @param returnType return type, or {@code null} if it could not be determined
 * @param location source location
 */
public record CallableDeclaration(
        SymbolKey key,
        List<SymbolKey> aliases,
        CallableKind kind,
        SymbolKey enclosing,
        List<String> parameterNames,
        String returnType,
        SourceLocation location)
        implements Declaration {
    /** Copies the lists. */
    public CallableDeclaration {
        aliases = List.copyOf(aliases);
        parameterNames = List.copyOf(parameterNames);
    }
}
