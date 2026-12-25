package dev.dominikbreu.archlens.extractor.frontend;

/**
 * Compiler settings of a module as far as its build declares them.
 *
 * @param languageVersion Kotlin language version, or {@code null} if unknown
 * @param jvmTarget bytecode target, or {@code null} if unknown
 */
public record FrontendSettings(String languageVersion, String jvmTarget) {
    /** Settings of a module whose build declares none. */
    public static final FrontendSettings UNKNOWN = new FrontendSettings(null, null);
}
