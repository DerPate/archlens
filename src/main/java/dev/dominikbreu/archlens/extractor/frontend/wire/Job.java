package dev.dominikbreu.archlens.extractor.frontend.wire;

import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import java.util.List;

/**
 * A complete description of one analysis; the worker knows nothing from earlier ones.
 *
 * @param modules all modules of the workspace, including those only needed to resolve references
 */
public record Job(List<FrontendModule> modules) {
    /** Copies the list. */
    public Job {
        modules = List.copyOf(modules);
    }
}
