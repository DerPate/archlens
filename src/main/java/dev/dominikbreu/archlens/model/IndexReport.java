package dev.dominikbreu.archlens.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** How an indexing run went and how much of its input it covers. */
public class IndexReport {
    /** Outcome of a run. */
    public enum Status {
        /** Every intended file was processed. References may still be unresolved. */
        COMPLETE,
        /** There are results, but some intended file could not be processed completely. */
        PARTIAL,
        /** There were files to process, and none gave a result. */
        FAILED
    }

    /**
     * Uses of other declarations in the code of a module.
     *
     * @param resolved uses with a certain target
     * @param inferred uses with an assumed target
     * @param ambiguous uses that fit several targets
     * @param unresolved uses without a known target
     */
    public record References(int resolved, int inferred, int ambiguous, int unresolved) {}

    /**
     * What one language's files in one module contributed.
     *
     * @param module name of the module
     * @param language language in lower case
     * @param languageVersion version the build declares, or {@code null}
     * @param discovered intended files
     * @param parsed files that were processed completely
     * @param failed files with a problem; declarations found in them nevertheless are kept
     * @param references how many references were resolved, or {@code null} if they are not counted
     */
    public record Coverage(
            String module,
            String language,
            String languageVersion,
            int discovered,
            int parsed,
            int failed,
            References references) {}

    /**
     * Something worth knowing about the analysis.
     *
     * @param module name of the module, or {@code null} for the run as a whole
     * @param language language in lower case, or {@code null}
     * @param severity {@code error}, {@code warning} or {@code info}
     * @param category short machine-readable category
     * @param message explanation for people
     * @param file affected file relative to its module, or {@code null}
     * @param line affected line, or 0
     */
    public record Diagnostic(
            String module, String language, String severity, String category, String message, String file, int line) {}

    /** Id the result is published under, or {@code null} before that. */
    public String snapshotId;
    /** When the run started, in ISO format. */
    public String startedAt;
    /** Time until publication. */
    public long durationMillis;
    /** Time per stage. */
    public Map<String, Long> stageMillis = new TreeMap<>();
    /** Versions of the server and of the analyses that ran. */
    public Map<String, String> versions = new TreeMap<>();
    /** Number of supplied libraries. */
    public int classpathEntries;
    /** Coverage of each module and language. */
    public List<Coverage> coverage = new ArrayList<>();
    /** Problems and notes. */
    public List<Diagnostic> diagnostics = new ArrayList<>();
    /** What the analysis does not do for the languages found. */
    public List<String> limitations = new ArrayList<>();

    /** Creates an empty report. */
    public IndexReport() {}

    /**
     * Judges the run.
     *
     * @param usable whether it found anything
     * @return the outcome
     */
    public Status status(boolean usable) {
        if (coverage.stream().allMatch(module -> module.failed() == 0)) return Status.COMPLETE;
        return usable ? Status.PARTIAL : Status.FAILED;
    }
}
