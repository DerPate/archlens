package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.List;

/**
 * A named type.
 *
 * @param key canonical key
 * @param aliases further JVM names
 * @param kind how the type is declared
 * @param owner qualified name of the enclosing type, or {@code null}
 * @param supertypes qualified names of the direct supertypes
 * @param annotations annotations of a Kotlin type, by simple name if nothing tells the package
 * @param location source location
 */
public record TypeDeclaration(
        SymbolKey key,
        List<SymbolKey> aliases,
        TypeKind kind,
        String owner,
        List<String> supertypes,
        List<String> annotations,
        SourceLocation location)
        implements Declaration {
    /** Copies the lists. */
    public TypeDeclaration {
        aliases = List.copyOf(aliases);
        supertypes = List.copyOf(supertypes);
        annotations = List.copyOf(annotations);
    }

    /**
     * Describes a type without known annotations.
     *
     * @param key canonical key
     * @param aliases further JVM names
     * @param kind how the type is declared
     * @param owner qualified name of the enclosing type, or {@code null}
     * @param supertypes qualified names of the direct supertypes
     * @param location source location
     */
    public TypeDeclaration(
            SymbolKey key,
            List<SymbolKey> aliases,
            TypeKind kind,
            String owner,
            List<String> supertypes,
            SourceLocation location) {
        this(key, aliases, kind, owner, supertypes, List.of(), location);
    }
}
