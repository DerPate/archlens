package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;

/**
 * A use of one declaration by another at one place.
 *
 * @param from key of the enclosing declaration
 * @param kind how the target is used
 * @param target name of the target as the frontend determined it, or {@code null} if it could not
 * @param text source text of the reference
 * @param location where the reference is, as opposed to where its target is declared
 */
public record SymbolReference(
        SymbolKey from, ReferenceKind kind, SymbolKey target, String text, SourceLocation location) {}
