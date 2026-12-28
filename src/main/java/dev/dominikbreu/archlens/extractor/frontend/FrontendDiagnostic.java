package dev.dominikbreu.archlens.extractor.frontend;

import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;

/**
 * Something a user should know about the analysis of a module.
 *
 * @param severity severity
 * @param category short machine-readable category
 * @param message explanation for people
 * @param location affected place, or {@code null} for the module as a whole
 */
public record FrontendDiagnostic(Severity severity, String category, String message, SourceLocation location) {}
