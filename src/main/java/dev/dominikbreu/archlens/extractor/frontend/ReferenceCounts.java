package dev.dominikbreu.archlens.extractor.frontend;

/**
 * How many uses of other declarations could be resolved, including those of platform types, which are
 * not reported one by one.
 *
 * @param resolved uses with a certain target
 * @param inferred uses whose only candidate does not fit completely, for example for lack of a library
 * @param ambiguous uses with several candidates
 * @param unresolved uses without any candidate
 */
public record ReferenceCounts(int resolved, int inferred, int ambiguous, int unresolved) {
    /** Nothing was counted. */
    public static final ReferenceCounts NONE = new ReferenceCounts(0, 0, 0, 0);

    /**
     * Adds other counts.
     *
     * @param other counts to add
     * @return the sums
     */
    public ReferenceCounts plus(ReferenceCounts other) {
        return new ReferenceCounts(
                resolved + other.resolved,
                inferred + other.inferred,
                ambiguous + other.ambiguous,
                unresolved + other.unresolved);
    }
}
