package dev.dominikbreu.archlens.extractor.frontend;

/**
 * A production source file of a module.
 *
 * @param language language of the file
 * @param path path relative to the module root, separated by {@code /}
 * @param fingerprint SHA-256 of the content in hexadecimal, or {@code null} if it could not be read
 */
public record SourceFile(Language language, String path, String fingerprint) {}
