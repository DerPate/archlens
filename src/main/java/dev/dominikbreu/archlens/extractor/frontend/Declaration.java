package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.util.List;

/** A declaration found in source, independent of its language. */
public sealed interface Declaration permits TypeDeclaration, CallableDeclaration, PropertyDeclaration {

    /**
     * Returns the name of the declaration in its own language.
     *
     * @return canonical key
     */
    SymbolKey key();

    /**
     * Returns the further names under which JVM code reaches the same declaration, such as a file
     * facade method or a property accessor.
     *
     * @return alias keys, possibly of another kind
     */
    List<SymbolKey> aliases();

    /**
     * Returns where the declaration is.
     *
     * @return location with a path relative to the module root
     */
    SourceLocation location();
}
