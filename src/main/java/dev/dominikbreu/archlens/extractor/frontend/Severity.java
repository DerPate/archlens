package dev.dominikbreu.archlens.extractor.frontend;

/** Severity of a {@link FrontendDiagnostic}. */
public enum Severity {
    /** Progress or context. */
    INFO,
    /** Results are usable but limited. */
    WARNING,
    /** An intended input could not be processed. */
    ERROR
}
